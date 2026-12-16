package at.esoren.vystormrails;

import static at.esoren.vystormrails.RailsFlags.Key.*;
import static at.esoren.vystormrails.Track.railAt;
import static at.esoren.vystormrails.Track.loaded;
import static at.esoren.vystormrails.Track.isRail;

import Vystorm.vystorm_core.compat.InventoryCompat;
import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages;
import Vystorm.vystorm_core._uiMethods.settings.ConfigEditor;
import Vystorm.vystorm_core.commands.Arg;
import Vystorm.vystorm_core.commands.CommandSpec;
import Vystorm.vystorm_core.commands.CoreCommands;
import Vystorm.vystorm_core.lang.Lang;
import Vystorm.vystorm_core.schedule.TaskGroup;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Rail;
import org.bukkit.block.sign.Side;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.RideableMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Vystorm Rails: faster minecarts with speed blocks and signs, braking before curves and slopes, stations, destinations
 * and switches, carts that go back into the inventory, mobs pushed off the track. Work happens only when a cart enters a
 * new block; sign lookups are cached per block.
 */
final class RailsPlugin implements Listener {
    final JavaPlugin owner;

    RailsPlugin(JavaPlugin owner) { this.owner = owner; }

    org.bukkit.Server getServer() { return owner.getServer(); }
    java.io.File getDataFolder() { return owner.getDataFolder(); }
    java.util.logging.Logger getLogger() { return owner.getLogger(); }
    org.bukkit.configuration.file.FileConfiguration getConfig() { return owner.getConfig(); }
    boolean isEnabled() { return owner.isEnabled(); }

    /** {@code station}: the fare station the cart leaves when the hold ends (null for freight stops). */
    private record Hold(long until, BlockFace direction, double speed, String station) {
        Hold(long until, BlockFace direction, double speed) { this(until, direction, speed, null); }
    }

    private record SignKey(UUID world, long position) {
        static SignKey of(Vystorm.vystorm_core.compat.PlatformCompatInterface platform, Block block) {
            return new SignKey(block.getWorld().getUID(), platform.getBlockKey(block));
        }
    }

    private final Map<SignKey, Optional<RailSign>> signCache = new java.util.concurrent.ConcurrentHashMap<>();
    private static final NamespacedKey PLATFORM = new NamespacedKey("vystormrails", "platform");
    private static final NamespacedKey PLATFORM_WORLD = new NamespacedKey("vystormrails", "platform_world");
    private static NamespacedKey platformKey(Player player) { return new NamespacedKey("vystormrails", "platform/" + player.getWorld().getUID()); }

    void pin(Player player, Network.Station stop) {
        if (destinationsOff || !stationStillThere(player.getWorld(), stop)) return;
        player.getPersistentDataContainer().set(platformKey(player), PersistentDataType.LONG, stop.key());
        if (player.getVehicle() instanceof Minecart cart && !scheduledTrain(cart))
            pinCart(cart, stop.key());
    }

    private static void pinCart(Minecart cart, long coordinate) {
        cart.getPersistentDataContainer().set(PLATFORM_WORLD, PersistentDataType.STRING, cart.getWorld().getUID().toString());
        cart.getPersistentDataContainer().set(PLATFORM, PersistentDataType.LONG, coordinate);
    }

    private static boolean platformWorldMatches(Minecart cart) {
        String world = cart.getPersistentDataContainer().get(PLATFORM_WORLD, PersistentDataType.STRING);
        return world == null || world.equals(cart.getWorld().getUID().toString());
    }

    private static final NamespacedKey WAIT = new NamespacedKey("vystormrails", "station_wait");
    private static final NamespacedKey PARK = new NamespacedKey("vystormrails", "park_on_exit");
    private static final NamespacedKey QUIET = new NamespacedKey("vystormrails", "quiet");
    private static final NamespacedKey HIDE_SPEED = new NamespacedKey("vystormrails", "hide_speed");
    private final Map<UUID, Long> noticeUntil = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Hold> holds = new java.util.concurrent.ConcurrentHashMap<>();
    /** Rebuilt as a whole by load() (1.27.0): carts on other region threads never see a half-filled map. */
    private volatile Map<Material, Double> blockSpeeds = new EnumMap<>(Material.class);
    private final Map<UUID, Network> networks = new java.util.concurrent.ConcurrentHashMap<>();
    /** Worlds whose network file was unreadable: moved aside and not saved until the next restart. */
    private final java.util.Set<UUID> brokenNetworks = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The Core hub; set first thing in onEnable. */
    private Vystorm.vystorm_core.API core;
    /** Created in onEnable: the cart blocks need Core's compatibility parts. */
    private CartBlocks cartBlocks;
    /** Auto-routing results per junction, heading and destination; valid for one revision of the world's network. */
    private final RouteCache routes = new RouteCache(10_000);
    private Trains trains;
    private boolean routing = true;
    private int routingLimit = 4000;
    private int favoritesLimit = 18;
    private Lang lang;
    private RailsPanels panels;
    private TaskGroup tasks;
    /** Hands cart and chunk work to the thread that owns it (Folia); at once on Paper, Purpur and Spigot. */
    private RegionWork work;
    /** The rail each held cart stood on at its last hold tick: the free-platform check of carts in other regions. */
    private final Map<UUID, Long> heldAt = new java.util.concurrent.ConcurrentHashMap<>();
    private NamespacedKey speedKey, destKey, ownerKey;
    private TrainLines lines;
    private Fares fares;
    private String header = "[rails]";
    private double defaultSpeed = 0.4, cap = 1.5, curveSpeed = 0.4, mobDamage = 4, pushSpeed = 0.25;
    private int lookahead = 3;
    private RailsFlags flags = RailsFlags.NONE;
    private boolean slowBeforeCurves = true, pushMobs = true, passPlayers = true, emptyPickup = false;
    private boolean returnOnExit = true, returnOnBreak = true, speedometer = true, arrivalTitle = true, arrivalClear = true;
    /**
     * signs.enabled, destinations.enabled and lines.enabled, read in load() because they are asked on every cart move.
     * Kept as "off" flags so a plugin object without load() (tests) behaves as before: everything on.
     */
    private boolean signsOff, destinationsOff, linesOff;
    /** 1.27.0: wait while the next platform is taken ({@code stations.wait-for-free-platform}), announce the next stop of a line. */
    private boolean waitForPlatform = true, announceNextStop = true;
    private long platformWaitMillis = 60_000;
    /** Carts whose stop is over but whose next platform is taken: cart -> {packed target platform, wait start}. */
    private final Map<UUID, long[]> platformWaits = new java.util.concurrent.ConcurrentHashMap<>();
    /** 1.27.0: when each riding player got into his cart, for the trip_time placeholder. */
    private final Map<UUID, Long> rideStarts = new java.util.concurrent.ConcurrentHashMap<>();
    /** 1.27.0: chunk tickets for carts on scheduled lines ({@code lines.keep-chunks-loaded}). */
    private LineChunks lineChunks;
    private boolean keepLineChunks = true;
    private int maxKeptCarts = 16;

    /** The Core hub for the classes of this plugin (they get the plugin in their constructor). */
    Vystorm.vystorm_core.API core() { return core; }

    /** Cart and chunk work on the owning thread (1.27.0); everything at once before onEnable (tests). */
    RegionWork work() { return work == null ? RegionWork.INLINE : work; }

    /** This plugin's task group (1.27.0), created first thing in onEnable. */
    TaskGroup tasks() { return tasks; }

    /** Work for a player on his next tick, on his thread (Folia); skipped when he left by then. */
    void nextTick(Player player, Runnable action) { tasks.entity(player, action); }

    /** A command as the player, on his thread (Folia); at once on Paper, Purpur and Spigot. */
    void playerCommand(Player player, String line) {
        if (tasks == null) player.performCommand(line); else tasks.command(player, line);
    }

    void onEnable() {
        core = CoreApi.api().orElseThrow();
        tasks = core.tasks().of(owner, "rails");
        work = new RegionWork(tasks);

        core.admin().updates().spigot(owner, 140076);
        owner.saveDefaultConfig();
        lang = core.lang().register(owner);
        flags = RailsFlags.create(CoreApi.has("area-flags"), core, owner, lang);
        cartBlocks = new CartBlocks(core.compat(), flags);
        cartBlocks.work(work);
        cartBlocks.reportCompatibility(getLogger());
        speedKey = new NamespacedKey(owner, "speed");
        destKey = new NamespacedKey(owner, "dest");
        ownerKey = new NamespacedKey(owner, "owner");
        openFares();
        try { lines = new TrainLines(this); }
        catch (Exception failure) { getLogger().severe("Train timetables unavailable; preserving lines.yml: " + failure); }
        trains = new Trains(owner, lang, flags);
        trains.work(work);
        trains.held(cart -> holds.containsKey(cart) || cartBlocks.busy(cart));
        cartBlocks.trains(trains);
        rides = new RideCounts(getDataFolder().toPath().resolve("riders.yml"), core.data().files());
        if (rides.problem() != null) getLogger().severe(rides.problem());
        load();
        getServer().getPluginManager().registerEvents(this, owner);
        handleBlockEvents(core.priority().stages());
        core.priority().stages().handle(owner, org.bukkit.event.world.EntitiesLoadEvent.class, EventStage.OBSERVE, this::loadedWaits);
        core.priority().stages().handle(owner, org.bukkit.event.player.PlayerJoinEvent.class, EventStage.OBSERVE, this::pendingReturns);
        getServer().getPluginManager().registerEvents(new NetworkMenu.Clicks(this), owner);
        getServer().getPluginManager().registerEvents(new StationPicker.Clicks(), owner);
        getServer().getPluginManager().registerEvents(new StationMenu.Clicks(this), owner);
        if (!registerPanels()) try {
            core.gui().registerMenu(owner, "network", lang.ref("menu-rails"), org.bukkit.Material.MINECART,
                    p -> RailSwitches.on(getConfig(), RailSwitches.MAP) && p.hasPermission("vystormrails.use"), this::openNetwork,
                    Vystorm.vystorm_core._uiMethods.menu.MenuCategory.WORLD.group(), lang.ref("menu-rails-desc"));
        } catch (RuntimeException noMainMenu) { getLogger().fine("Vystorm Core main menu not available: " + noMainMenu); }
        getServer().getPluginManager().registerEvents(new FavoritesMenu.Clicks(), owner);
        cartBlocks.notices((player, key) -> core.compat().platform().sendActionBar(player, lang.component(player, key)));
        getServer().getPluginManager().registerEvents(cartBlocks, owner);
        cartBlocks.handleSharedEvents(owner, core.priority().stages());
        getServer().getPluginManager().registerEvents(trains, owner);
        trains.handleSharedEvents(core.priority().stages());
        CartRemovals.register(owner, cartBlocks, trains);
        trains.restoreLoaded();
        RailSurvey survey = new RailSurvey(this);
        survey.start();
        tasks.timer(1L, 1L, survey::tick);
        tasks.timer(1L, 1L, this::tickHolds);
        tasks.timer(1L, 1L, () -> cartBlocks.tick(getServer().getOnlinePlayers()));
        tasks.timer(1L, 1L, trains::tick);
        tasks.timer(1200L, 1200L, routes::clear);
        tasks.timer(100L, 100L, () -> { if (!signsOff && activeLines() != null) lines.retryServices(); });
        tasks.timer(10L, 10L, this::tickSpeedometer);
        tasks.timer(6000L, 6000L, () -> saveNetworks(true));
        if (lines != null) lines.start();
        lineChunks = new LineChunks(owner, getDataFolder().toPath().resolve("kept-chunks.yml"), core.data().files(), getLogger());
        if (lines != null && getConfig().getBoolean("lines.keep-chunks-loaded", true) && RailSwitches.on(getConfig(), RailSwitches.LINES))
            lineChunks.restore(System.currentTimeMillis());
        tasks.timer(20L, 20L, this::tickLineChunks);
        for (World world : getServer().getWorlds())
            for (Minecart cart : world.getEntitiesByClass(Minecart.class))
                work.cart(cart, new RegionWork.Key("wait", cart.getUniqueId()), () -> restoreWait(cart), null);
        core.settings().config().register(owner, "config.yml", this::load);
        describeSwitches();
        try {
            RailsPlaceholders.register(core.placeholders(), owner, lang, placeholderSource());
        } catch (RuntimeException unavailable) { getLogger().warning("Placeholders not registered: " + unavailable); }
        rankingsReady = true;
        applyRankings();
        tasks.timer(1200L, 1200L, this::saveRides);
        core.command().register(owner, lang, commandSpec(this));
        RailsMenuEntries.register(this);
    }

    void onDisable() {
        if (panels != null) {
            try { panels.close(); }
            catch (RuntimeException failure) { getLogger().fine("Rail panels could not close: " + failure); }
            panels = null;
        }
        if (tasks != null) tasks.close();
        for (Player player : getServer().getOnlinePlayers()) {
            if (!RegionWork.mine(player)) continue; // Folia: players are kicked before plugins stop
            var holder = InventoryCompat.top(player.getOpenInventory()).getHolder();
            if (holder instanceof NetworkMenu || holder instanceof FavoritesMenu) player.closeInventory();
        }
        if (lineChunks != null) lineChunks.release();
        holds.clear();
        signCache.clear();
        if (cartBlocks != null) cartBlocks.clear();
        if (trains != null) trains.clear();
        routes.clear();
        saveNetworks(false);
        networks.clear();
        if (rides != null) {
            try { rides.write(rides.takeChanges()); }
            catch (java.io.IOException failure) { getLogger().warning("Could not save riders.yml: " + failure.getMessage()); }
        }
        if (core != null) core.settings().config().unregister(owner);
    }

    private boolean registerPanels() {
        try {
            RailsPanels created = new RailsPanels(this);
            created.register();
            panels = created;
            return true;
        } catch (RuntimeException failure) {
            getLogger().fine("Rail panels unavailable; using chest menus: " + failure);
            return false;
        }
    }

    void openNetwork(Player player) { openMenu(player, false); }
    void openStations(Player player) {
        if (panels != null) panels.stations(player); else openNetwork(player);
    }

    void openFavorites(Player player) { openMenu(player, true); }

    /** Answers with the shared off message when a feature is switched off (1.21.0); true when it is off. */
    boolean off(CommandSender sender, String key) {
        if (RailSwitches.on(getConfig(), key)) return false;
        lang.send(sender, RailSwitches.OFF);
        return true;
    }

    /**
     * For a feature whose own switch is on: answers "This needs <name> (<path>), which is switched off on this
     * server." when the switch {@code key} it depends on is off (1.21.1); true when it is off.
     */
    boolean needs(CommandSender sender, String key) {
        if (RailSwitches.on(getConfig(), key)) return false;
        lang.send(sender, RailSwitches.NEEDS, "switch", lang.plain(sender, RailSwitches.labelKey(key)), "path", key);
        return true;
    }

    /** One-line descriptions for /vadmin features and the older booleans declared as switches (1.21.0). */
    private void describeSwitches() {
        try { declareSwitches(core.settings().config(), owner, lang); }
        catch (RuntimeException unavailable) { getLogger().fine("Switch descriptions unavailable: " + unavailable); }
    }

    /** What Core receives for {@code /vadmin features} (FeatureLabelsTest runs exactly this). */
    static void declareSwitches(Vystorm.vystorm_core._uiMethods.settings.ConfigEditorInterface config, org.bukkit.plugin.Plugin plugin, Vystorm.vystorm_core.lang.Lang lang) {
        for (String path : RailSwitches.all()) {
            String description = lang.ref(RailSwitches.descriptionKey(path));
            String label = lang.ref(RailSwitches.labelKey(path));
            if (RailSwitches.DECLARED.contains(path)) config.feature(plugin, path, label, description);
            else config.label(plugin, path, label, description);
        }
        config.label(plugin, "lines.late-grace-seconds", lang.ref("rail-grace"), lang.ref("rail-grace-desc"));
        config.label(plugin, "stations.max-platform-wait-seconds", lang.ref("rail-platform-wait"), lang.ref("rail-platform-wait-desc"));
        config.label(plugin, "lines.max-kept-carts", lang.ref("rail-kept-carts"), lang.ref("rail-kept-carts-desc"));
    }

    /** Scheduled lines while lines.enabled is on, else null (1.21.0): carts then ride as if no line were set. */
    /** What the rails placeholders read, looked up at call time. */
    RailsPlaceholders.Source placeholderSource() {
        return new RailsPlaceholders.Source() {
            public boolean destinationsOn() { return !destinationsOff; }
            public boolean faresOn() { return faresEnabled(); }
            public boolean favoritesOn() { return RailSwitches.on(getConfig(), RailSwitches.FAVORITES); }
            public boolean stationsOn() { return RailSwitches.on(getConfig(), RailSwitches.STATIONS); }
            public String destination(Player player) {
                return player.getVehicle() instanceof Minecart cart ? RailsPlugin.this.destination(cart) : RailsPlugin.this.destination(player);
            }
            public Network network(World world) { return RailsPlugin.this.network(world); }
            public long ticketUntil(UUID player, long now) { return fares == null ? 0 : fares.ticket(player, now); }
            public double fare(Player player, String station) { return fares == null ? 0 : fares.fare(worldId(player), station); }
            public double fare(String station) { return fares == null ? 0 : fares.fare(station); }
            public int favorites(Player player) { return Favorites.read(player, player.getWorld().getUID()).size(); }
            public long rideStarted(Player player) { return rideStarts == null ? 0 : rideStarts.getOrDefault(player.getUniqueId(), 0L); }
        };
    }

    long lateGraceMillis() { return Math.clamp(getConfig().getLong("lines.late-grace-seconds", 0), 0, 60) * 1000; }

    TrainLines activeLines() { return linesOff ? null : lines; }

    private void openMenu(Player player, boolean favorites) {
        if (!isEnabled() || !player.hasPermission("vystormrails.use")) return;
        // The favorites page is a view of the network map: with the map off it names that switch (1.21.1).
        if (favorites ? off(player, RailSwitches.FAVORITES) || needs(player, RailSwitches.MAP) : off(player, RailSwitches.MAP)) return;
        if (panels != null) {
            try { if (panels.open(player, favorites)) return; }
            catch (RuntimeException failure) { getLogger().fine("Rail panel could not open; using chest menu: " + failure); }
        }
        if (favorites) FavoritesMenu.open(this, player); else NetworkMenu.open(this, player);
    }

    @EventHandler
    public void onPanelQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        noticeUntil.remove(event.getPlayer().getUniqueId());
        if (panels != null) panels.forget(event.getPlayer().getUniqueId());
    }

    /**
     * Start and reload read config.yml through here. A file with a YAML error is never saved over: it is reported and
     * left as it is (jar defaults at start, the last good settings on a reload). Returns the problem or null.
     */
    static String readConfig(org.bukkit.plugin.java.JavaPlugin plugin, boolean reload) {
        String problem = YamlCheck.readConfig(plugin, reload);
        if (problem == null && !plugin.getConfig().contains("favorites.max-per-world", true)) {
            plugin.getConfig().set("favorites.max-per-world", 18);
            plugin.saveConfig();
        }
        return problem;
    }

    /** True once config.yml was applied; a later broken file then keeps these settings. */
    private boolean configLoaded;
    private boolean tutorialRegistered;

    private void updateTutorial() {
        boolean enabled = RailSwitches.on(getConfig(), RailSwitches.TUTORIAL);
        if (tutorialRegistered == enabled) return;
        try {
            if (enabled) core.registerTutorial(owner);
            else core.gui().unregisterMenu(owner, "tutorial");
            tutorialRegistered = enabled;
        } catch (RuntimeException | LinkageError unavailable) { getLogger().fine("Tutorial registration unavailable: " + unavailable); }
    }
    private java.util.Set<String> acceptedHeaders = java.util.Set.of();
    private final java.util.Set<SignKey> oldSigns = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void loadHeaders(String oldHeader) {
        Path file = getDataFolder().toPath().resolve("sign-headers.txt");
        try {
            var known = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            if (Files.isRegularFile(file)) known.addAll(Files.readAllLines(file));
            if (!known.contains(header)) {
                if (Files.exists(file) && oldHeader != null) known.add(oldHeader);
                known.add(header);
                core.data().files().write(file, String.join("\n", known).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            known.remove(header);
            acceptedHeaders = known;
        } catch (IOException failure) { getLogger().warning("Cannot store sign header history: " + failure); }
    }

    private void openFares() {
        Path file = getDataFolder().toPath().resolve("fares.yml");
        try { fares = Fares.open(file, core.data().files()); }
        catch (IOException | RuntimeException invalid) {
            if (Files.isRegularFile(file)) YamlCheck.backup(file, getLogger(), invalid.toString());
            getLogger().severe("Fare sales and edits paused. Repair " + file.getFileName() + " and run /rails reload: " + invalid);
        }
    }

    private void recoverFiles() {
        Path folder = getDataFolder().toPath();
        if (fares == null && Files.isRegularFile(folder.resolve("fares.yml"))) {
            openFares();
            if (fares != null) getLogger().info("Fare ledger restored. Sales and fare edits resumed.");
        }
        if (lines == null && Files.isRegularFile(folder.resolve("lines.yml"))) {
            try {
                lines = new TrainLines(this);
                lines.start();
                getLogger().info("Timetable restored. Scheduled services resumed.");
            } catch (Exception failure) { getLogger().severe("Cannot restore lines.yml: " + failure); }
        }
        if (lines != null) try { lines.reloadSuspended(); }
        catch (Exception failure) { getLogger().severe("Cannot reload suspended timetable: " + failure); }
        Path riders = folder.resolve("riders.yml");
        if (rides != null && rides.problem() != null && Files.isRegularFile(riders) && YamlCheck.problem(riders.toFile()) == null) {
            rides = new RideCounts(riders, core.data().files());
            if (rides.problem() == null) getLogger().info("Rider ledger restored. Counting resumed.");
        }
        for (UUID world : List.copyOf(brokenNetworks)) {
            Path file = networkFile(world);
            if (!Files.isRegularFile(file)) continue;
            try {
                Network repaired = Network.load(Files.readAllBytes(file));
                repaired.mergeSurvey(networks.get(world));
                networks.put(world, repaired);
                brokenNetworks.remove(world);
                routes.clear();
                getLogger().info("Restored " + file.getFileName() + ". Map saving resumed.");
            } catch (IOException | RuntimeException failure) { getLogger().warning("Map still unreadable: " + file); }
        }
    }

    String load() {
        List<Boolean> listed = listing(getConfig());
        String problem = readConfig(owner, configLoaded);
        if (problem != null && configLoaded) return problem;
        if (core != null && getConfig().getBoolean("fares.enabled", true) && economy() == null)
            getLogger().info("Station fares are inactive until a Vault economy is available.");
        if (configLoaded && rankingsReady) recoverFiles();
        if (core != null) updateTutorial();
        configLoaded = true;
        refreshIfChanged(listed);
        favoritesLimit = Math.clamp(getConfig().getInt("favorites.max-per-world", 18), 0, 54);
        if (lang != null) lang.reload();
        String oldHeader = header;
        header = getConfig().getString("sign-header", "[rails]").strip();
        if (getDataFolder() != null) loadHeaders(oldHeader);
        cap = Math.clamp(ConfigNumbers.read(getConfig(), "speed.cap", 1.5), 0.1, 4.0);
        defaultSpeed = Math.clamp(ConfigNumbers.read(getConfig(), "speed.default", 0.4), 0.05, cap);
        slowBeforeCurves = getConfig().getBoolean("speed.slow-before-curves", true);
        signsOff = !RailSwitches.on(getConfig(), RailSwitches.SIGNS);
        destinationsOff = !RailSwitches.on(getConfig(), RailSwitches.DESTINATIONS);
        linesOff = !RailSwitches.on(getConfig(), RailSwitches.LINES);
        curveSpeed = Math.clamp(ConfigNumbers.read(getConfig(), "speed.curve-speed", 0.4), 0.05, cap);
        lookahead = Math.clamp(getConfig().getInt("speed.lookahead", 3), 1, 8);
        Map<Material, Double> blockSpeeds = new EnumMap<>(Material.class);
        var blocks = RailSwitches.on(getConfig(), RailSwitches.SPEED_BLOCKS) ? getConfig().getConfigurationSection("speed.blocks") : null;
        if (blocks != null) {
            for (String key : blocks.getKeys(false)) {
                double speed = blocks.getDouble(key);
                if (!Double.isFinite(speed) || speed <= 0) continue;
                String name = key.toUpperCase(Locale.ROOT);
                if (name.startsWith("*")) {
                    String suffix = name.substring(1);
                    for (Material material : Material.values()) if (material.isBlock() && material.name().endsWith(suffix)) blockSpeeds.put(material, Math.min(speed, cap));
                } else {
                    Material material = Material.matchMaterial(name);
                    if (material != null && material.isBlock()) blockSpeeds.put(material, Math.min(speed, cap));
                    else getLogger().warning("speed.blocks: unknown block " + key);
                }
            }
        }
        this.blockSpeeds = blockSpeeds;
        pushMobs = getConfig().getBoolean("collisions.push-mobs", true);
        mobDamage = Math.max(0, ConfigNumbers.read(getConfig(), "collisions.mob-damage", 4));
        pushSpeed = Math.max(0, ConfigNumbers.read(getConfig(), "collisions.min-speed", 0.25));
        passPlayers = getConfig().getBoolean("collisions.pass-through-players", true);
        emptyPickup = getConfig().getBoolean("collisions.empty-carts-pick-up-mobs", false);
        returnOnExit = getConfig().getBoolean("pickup.on-exit", true);
        returnOnBreak = getConfig().getBoolean("pickup.on-break", true);
        speedometer = getConfig().getBoolean("speedometer", true);
        arrivalTitle = getConfig().getBoolean("arrival.title", true);
        waitForPlatform = getConfig().getBoolean("stations.wait-for-free-platform", true);
        platformWaitMillis = Math.clamp(getConfig().getInt("stations.max-platform-wait-seconds", 60), 5, 600) * 1000L;
        announceNextStop = getConfig().getBoolean("lines.announce-next-stop", true);
        keepLineChunks = getConfig().getBoolean("lines.keep-chunks-loaded", true);
        maxKeptCarts = Math.clamp(getConfig().getInt("lines.max-kept-carts", 16), 1, 128);
        arrivalClear = getConfig().getBoolean("arrival.clear-destination", true);
        cartBlocks.load(getConfig().getConfigurationSection("cart-blocks"), getLogger());
        if (trains != null) trains.load(getConfig().getConfigurationSection("trains"), cap);
        String payee = getConfig().getString("fares.payee", "").strip();
        if (!payee.isEmpty() && economy() != null && core.compat().platform().getOfflinePlayerIfCached(payee) == null)
            getLogger().warning("Fare payee is unknown: " + payee + ". Unpaid deposits will be recorded in the server log.");
        routing = getConfig().getBoolean("routing.enabled", true);
        routingLimit = Math.clamp(getConfig().getInt("routing.search-limit", 4000), 100, 50_000);
        routes.clear();
        signCache.clear();
        rankingsOff = !RailSwitches.on(getConfig(), RailSwitches.RANKINGS);
        applyRankings();
        return problem;
    }

    // ---- rankings rails:distance and rails:trips (1.22.0) -----------------------------------------------------------

    private RideCounts rides;
    /** rankings.enabled, read in load() because it is asked on every cart move; an "off" flag like the others. */
    private boolean rankingsOff;
    /** True once onEnable registered the placeholders; the first load() declares nothing yet. */
    private boolean rankingsReady;

    /**
     * Declares the rankings on a Core with the capability {@code placeholder-rankings} (0.67.0); on an older Core
     * nothing happens. At start and after every reload, so {@code rankings.enabled} applies without a restart.
     */
    private void applyRankings() {
        if (!rankingsReady || core == null) return;
        boolean has;
        try { has = CoreApi.has("placeholder-rankings"); } catch (RuntimeException | LinkageError old) { has = false; }
        RailsPlaceholders.rankings(core.placeholders(), owner, has, !rankingsOff, rides, lang, getLogger());
    }

    /** Blocks ridden by every player in a moving minecart (VehicleMoveEvent: one step per tick). */
    void countRide(Minecart cart, Location from, Location to) {
        if (rankingsOff || rides == null || !(cart instanceof RideableMinecart) || from.getWorld() != to.getWorld()) return;
        List<Entity> passengers = cart.getPassengers();
        if (passengers.isEmpty()) return;
        double dx = to.getX() - from.getX(), dy = to.getY() - from.getY(), dz = to.getZ() - from.getZ();
        double blocks = Math.sqrt(dx * dx + dy * dy + dz * dz);
        for (Entity rider : passengers) if (rider instanceof Player player) rides.moved(player.getUniqueId(), player.getName(), blocks);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void startRide(VehicleEnterEvent event) {
        if (rideStarts != null && event.getVehicle() instanceof Minecart && event.getEntered() instanceof Player player) rideStarts.put(player.getUniqueId(), System.currentTimeMillis());
        if (rides != null && event.getVehicle() instanceof Minecart && event.getEntered() instanceof Player player) rides.start(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void endRide(VehicleExitEvent event) {
        if (rideStarts != null && event.getExited() instanceof Player player) rideStarts.remove(player.getUniqueId());
        if (rides != null && event.getExited() instanceof Player player) rides.end(player.getUniqueId());
    }

    @EventHandler
    public void endRideOnQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        if (rideStarts != null) rideStarts.remove(event.getPlayer().getUniqueId());
        if (rides != null) rides.end(event.getPlayer().getUniqueId());
    }

    /** At most once a minute: writes riders.yml off the server thread when something changed. */
    private void saveRides() {
        RideCounts store = rides;
        RideCounts.Snapshot changes = store == null ? null : store.takeChanges();
        if (changes == null) return;
        tasks.async(() -> {
            try { store.write(changes); }
            catch (java.io.IOException failure) {
                getLogger().warning("Could not save riders.yml: " + failure.getMessage());
                tasks.later(1L, store::failed);
            }
        });
    }

    // ---- movement -------------------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMove(VehicleMoveEvent event) {
        if (!(event.getVehicle() instanceof Minecart cart)) return;
        countRide(cart, event.getFrom(), event.getTo());
        if (cartBlocks.busy(cart.getUniqueId())) return;
        Location from = event.getFrom(), to = event.getTo();
        if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) return;
        Block rail = railAt(to.getBlock());
        if (rail == null) return;
        network(rail.getWorld()).add(rail.getX(), rail.getZ());
        Vector velocity = cart.getVelocity();
        BlockFace heading = Track.heading(velocity.getX(), velocity.getZ());
        if (heading == null) heading = Track.heading(to.getX() - from.getX(), to.getZ() - from.getZ());

        // Coupled carts behind the front of a train only follow: no stations, no switches of their own.
        if (trains.trailing(cart.getUniqueId())) {
            for (RailSign sign : actingSigns(rail)) if (sign.kind() == RailSign.Kind.SPEED || sign.kind() == RailSign.Kind.DEST || sign.kind() == RailSign.Kind.FREIGHT) act(cart, rail, sign, heading);
            return;
        }
        // A switch one block ahead is set before the cart gets there.
        if (heading != null) {
            Block ahead = railAt(rail.getRelative(heading));
            if (ahead != null) route(cart, ahead, heading);
        }
        for (RailSign sign : actingSigns(rail)) act(cart, rail, sign, heading);
        if (heading != null) route(cart, rail, heading);
        cart.setMaxSpeed(maxSpeed(cart, rail, heading));
    }

    /** Top speed here: the block below the rail, else the cart's own speed (signs), else the default; braked before curves. */
    double maxSpeed(Minecart cart, Block rail, BlockFace heading) {
        Block support = rail.getRelative(BlockFace.DOWN);
        Double block = blockSpeeds.get(support.getType());
        if (block != null && !flags.allowed(RAIL_SPEED, support.getLocation())) block = null;
        double speed = block != null ? block : cart.getPersistentDataContainer().getOrDefault(speedKey, PersistentDataType.DOUBLE, defaultSpeed);
        speed = Math.min(speed, cap);
        if (slowBeforeCurves && speed > curveSpeed && heading != null && flags.allowed(RAIL_SPEED, rail.getLocation()) && Track.bendAhead(rail, heading, lookahead, blockAtEnd -> cartBlocks.launches(blockAtEnd))) speed = curveSpeed;
        return speed;
    }

    private void route(Minecart cart, Block rail, BlockFace heading) {
        if (rail.getType() != Material.RAIL || !(rail.getBlockData() instanceof Rail data)) return;
        BlockFace exit = null;
        boolean signed = false;
        for (RailSign sign : actingSigns(rail)) {
            if (sign.kind() != RailSign.Kind.SWITCH) continue;
            exit = sign.route(destination(cart));
            if (exit != null && !flags.allowed(RAIL_ROUTING, rail.getLocation())) return;
            signed = true;
            break;
        }
        if (!signed) exit = autoRoute(cart, rail, heading);
        Rail.Shape shape = exit == null ? null : Track.junction(heading, exit);
        if (shape != null && data.getShapes().contains(shape) && data.getShape() != shape) {
            data.setShape(shape);
            rail.setBlockData(data, false);
        }
    }

    /** Auto-routing: at a junction without switch sign, the way towards the cart's destination station; null otherwise. */
    private BlockFace autoRoute(Minecart cart, Block rail, BlockFace heading) {
        if (!routing) return null;
        String dest = destination(cart);
        if (dest == null || dest.isBlank() || !flags.allowed(RAIL_ROUTING, rail.getLocation())) return null;
        World world = rail.getWorld();
        Long platform = selectedPlatform(cart, dest);
        String key = String.valueOf(platform) + ":" + core.compat().platform().getBlockKey(rail) + ":" + heading + ":" + dest.toLowerCase(Locale.ROOT);
        long revision = network(world).revision();
        Optional<BlockFace> cached = routes.get(world.getUID(), revision, key);
        if (cached != null) {
            routeNotice(cart, dest, routes.notice(world.getUID(), key));
            return cached.orElse(null);
        }
        String notice = null;
        Router.Grid grid = new WorldGrid(world);
        BlockFace exit = null;
        if (Router.junction(grid, rail.getX(), rail.getY(), rail.getZ())) {
            List<Router.Target> targets = new ArrayList<>();
            for (Network.Station station : network(world).stations())
                if ((platform == null || platform == station.key()) && station.name().equalsIgnoreCase(dest)) targets.add(new Router.Target(station.x(), station.y(), station.z()));
            Router.Turn turn = Router.search(grid, rail.getX(), rail.getY(), rail.getZ(), heading, targets, routingLimit);
            exit = turn.exit();
            notice = exit == null ? "rail-route-missing" : turn.estimated() ? "rail-route-estimated" : "confirmed";
            routeNotice(cart, dest, notice);
        }
        routes.put(world.getUID(), revision, key, exit, notice);
        return exit;
    }

    private static final NamespacedKey ROUTE_NOTICE = new NamespacedKey("vystormrails", "route_notice");

    private void routeNotice(Minecart cart, String destination, String notice) {
        if (notice == null) return;
        var data = cart.getPersistentDataContainer();
        if (notice.equals("confirmed")) { data.remove(ROUTE_NOTICE); return; }
        String state = notice + "/" + destination;
        if (state.equals(data.get(ROUTE_NOTICE, PersistentDataType.STRING))) return;
        data.set(ROUTE_NOTICE, PersistentDataType.STRING, state);
        for (Entity rider : trainPassengers(cart)) if (rider instanceof Player player) lang.send(player, notice, "dest", destination);
    }

    /** The loaded world for the router; never loads chunks. */
    private record WorldGrid(World world) implements Router.Grid {
        @Override public boolean loaded(int x, int z) { return RegionWork.mine(world, x >> 4, z >> 4) && world.isChunkLoaded(x >> 4, z >> 4); }

        @Override public Rail.Shape rail(int x, int y, int z) {
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) return null;
            Block block = world.getBlockAt(x, y, z);
            return isRail(block.getType()) && block.getBlockData() instanceof Rail data ? data.getShape() : null;
        }

        @Override public boolean plain(int x, int y, int z) {
            return y >= world.getMinHeight() && y < world.getMaxHeight() && world.getBlockAt(x, y, z).getType() == Material.RAIL;
        }
    }

    private void act(Minecart cart, Block rail, RailSign sign, BlockFace heading) {
        PersistentDataContainer data = cart.getPersistentDataContainer();
        switch (sign.kind()) {
            case SPEED -> {
                if (sign.speed() <= 0) data.remove(speedKey);
                else data.set(speedKey, PersistentDataType.DOUBLE, Math.min(sign.speed(), cap));
            }
            case DEST -> {
                if (destinationsOff || scheduledTrain(cart)) return;
                cartDestination(cart, sign.text());
                for (Entity rider : cart.getPassengers())
                    if (rider instanceof Player player) {
                        pauseSpeedometer(player);
                        core.compat().platform().sendActionBar(player, lang.component(player, "dest-set", "dest", sign.text()));
                    }
            }
            case COLLECT -> {
                if (!scheduled(cart) && cart instanceof RideableMinecart && cart.getPassengers().isEmpty() && !trains.coupled(cart.getUniqueId())) collect(cart);
            }
            case STATION -> {
                network(rail.getWorld()).station(new Network.Station(sign.text(), rail.getX(), rail.getY(), rail.getZ()));
                if (holds.containsKey(cart.getUniqueId())) return;
                BlockFace onwards = sign.direction() != null ? sign.direction() : heading;
                double speed = Math.max(cart.getVelocity().length(), Math.max(defaultSpeed, 0.2));
                cart.setVelocity(new Vector());
                Location center = rail.getLocation().add(0.5, cart.getLocation().getY() - rail.getY(), 0.5);
                center.setYaw(cart.getLocation().getYaw());
                core.compat().passengers().teleportRetainingPassengers(cart, center);
                long platform = Network.pack(rail.getX(), rail.getY(), rail.getZ());
                String destination = destination(cart);
                Long selected = selectedPlatform(cart, destination);
                boolean arrived = arrived(sign.text(), destination) && (selected == null || selected == platform);
                long until = System.currentTimeMillis() + sign.seconds() * 1000L;
                TrainLines active = activeLines();
                boolean scheduled = active != null && active.bound(cart);
                long departure = active == null ? -1 : active.arrive(cart, sign.text(), until, onwards, speed);
                if (departure == 0) return;
                Hold hold = new Hold(departure > 0 ? departure : until, onwards, speed, sign.text());
                holds.put(cart.getUniqueId(), hold);
                if (departure < 0) saveWait(cart, hold);
                long waitSeconds = Math.max(0, ((departure > 0 ? departure : until) - System.currentTimeMillis() + 999) / 1000);
                for (Entity rider : trainPassengers(cart))
                    if (rider instanceof Player player) {
                        previewFare(player, player.getVehicle() instanceof Minecart seat ? seat : cart, sign.text(), hold.until());
                        String name = sign.text().isBlank() ? lang.plain(player, "station-unnamed") : sign.text();
                        core.compat().platform().sendActionBar(player, waitSeconds >= 180
                                ? lang.component(player, "rail-arrival-time", "station", name, "time", clockTime(hold.until()), "wait", waitText(player, waitSeconds))
                                : lang.component(player, "station-arrive", "station", name, "seconds", Long.toString(waitSeconds)));
                        boolean reached = arrived;
                        if (!scheduled) {
                            String personal = destination(player);
                            if (personal != null) reached = arrived(sign.text(), personal)
                                    && matchesPlatform(player.getPersistentDataContainer(), platformKey(player), platform);
                        }
                        if (!quiet(player) && !(reached && arrivalTitle)) player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, 1.2f);
                        if (reached && arrivalTitle) {
                            core.compat().platform().showTitle(player, net.kyori.adventure.title.Title.title(lang.component(player, "arrival-title", "station", name),
                                    lang.component(player, arrivalClear && !scheduled ? "arrival-subtitle-cleared" : "arrival-subtitle", "station", name)));
                            if (!quiet(player)) player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 1.0f);
                        }
                    }
                if (arrivalClear && !scheduled) clearDestination(cart, sign.text(), platform);
            }
            case FREIGHT -> {
                if (!(cart instanceof org.bukkit.inventory.InventoryHolder holder) || holds.containsKey(cart.getUniqueId()) || !freightEnabled()
                        || !flags.allowed(FREIGHT, rail.getLocation())) return;
                org.bukkit.inventory.Inventory container = freightContainer(rail, sign.direction());
                if (container == null) return;
                int limit = Math.clamp(getConfig().getInt("freight.items-per-stop", 256), 1, 3456);
                int moved = switch (sign.text()) {
                    case "load" -> Freight.move(container, holder.getInventory(), limit);
                    case "unload" -> Freight.move(holder.getInventory(), container, limit);
                    default -> Freight.exchange(holder.getInventory(), container, limit);
                };
                freightMoved += moved;
                double speed = Math.max(cart.getVelocity().length(), Math.max(defaultSpeed, 0.2));
                if (moved > 0 && sign.seconds() > 0) {
                    cart.setVelocity(new Vector());
                    Hold hold = new Hold(System.currentTimeMillis() + sign.seconds() * 1000L, heading, speed);
                    holds.put(cart.getUniqueId(), hold);
                    saveWait(cart, hold);
                }
            }
            case SWITCH -> { }
        }
    }

    private long freightMoved;

    boolean freightEnabled() { return getConfig().getBoolean("freight.enabled", true); }

    /** The nearest chest, barrel, hopper or other container next to the rail or its support block, or null. */
    private org.bukkit.inventory.Inventory freightContainer(Block rail, BlockFace selected) {
        Block support = rail.getRelative(BlockFace.DOWN);
        for (Block base : new Block[] {rail, support})
            for (BlockFace face : new BlockFace[] {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.DOWN}) {
                if (selected != null && face != selected) continue;
                Block near = base.getRelative(face);
                if (!loaded(near)) continue;
                if (core.compat().platform().getState(near, false) instanceof org.bukkit.block.Container container) return container.getInventory();
            }
        return null;
    }

    // ---- tickets and fares ----------------------------------------------------------------------------------------

    boolean faresEnabled() { return fares != null && getConfig().getBoolean("fares.enabled", true); }

    boolean economyReady() { return core != null && economy() != null; }

    private Vystorm.vystorm_core._integrations.vault.VaultInterface economy() {
        try { var vault = core.vault(); return vault != null && vault.isEconomyAvailable() ? vault : null; }
        catch (RuntimeException | LinkageError none) { return null; }
    }

    /** Riders of a cart leaving a fare station pay (or show a day ticket); who cannot pay stays at the station. */
    private static UUID worldId(Entity entity) {
        return entity.getWorld() == null ? null : entity.getWorld().getUID();
    }

    private void previewFare(Player player, Minecart cart, String station, long departure) {
        if (!faresEnabled()) return;
        double price = fares.fare(worldId(cart), station);
        var vault = economy();
        if (price <= 0 || vault == null) return;
        if (player.hasPermission("vystormrails.fare.free") || !flags.allowed(FARES, player, cart.getLocation())) return;
        long now = System.currentTimeMillis(), expiry = fares.ticket(player.getUniqueId(), now);
        if (expiry > now) showExpiry(player, expiry, now);
        if (expiry <= Math.max(now, departure)) lang.send(player, "fare-preview", "fare", vault.format(price));
    }

    private void showExpiry(Player player, long expiry, long now) {
        lang.send(player, "ticket-expiry", "minutes", Math.ceilDiv(expiry - now, 60_000L), "expiry", clockTime(expiry));
    }

    String waitText(Player player, long seconds) {
        long minutes = Math.ceilDiv(seconds, 60L);
        if (minutes < 60) return lang.plain(player, "rail-minutes", "minutes", minutes);
        return lang.plain(player, "rail-hours-minutes", "hours", minutes / 60, "minutes", minutes % 60);
    }

    /** Day-ticket quote end as a plain UTC date and time ("2026-12-13 14:05"); the message adds "(UTC)" (1.26.1). */
    static String ticketQuoteTime(long millis) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneOffset.UTC)
                .format(java.time.Instant.ofEpochMilli(millis));
    }

    static String clockTime(long millis) {
        return java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'").withZone(java.time.ZoneOffset.UTC)
                .format(java.time.Instant.ofEpochMilli(millis));
    }

    private void chargeFares(Minecart cart, String station) {
        if (!faresEnabled()) return;
        double fare = fares.fare(worldId(cart), station);
        if (fare <= 0) return;
        var economy = economy();
        if (economy == null) return;
        long now = System.currentTimeMillis();
        String payee = getConfig().getString("fares.payee", "");
        for (Entity rider : List.copyOf(cart.getPassengers())) {
            if (!(rider instanceof Player player) || player.hasPermission("vystormrails.fare.free")) continue;
            if (fares.ticket(player.getUniqueId(), now) > 0 || !flags.allowed(FARES, player, cart.getLocation())) continue;
            if (!economy.has(player, fare) || !economy.withdraw(player, fare).successful()) {
                cart.removePassenger(player);
                lang.send(player, "fare.unpaid", "station", station, "fare", economy.format(fare), "ticket", economy.format(dayTicketPrice()));
                continue;
            }
            if (payee != null && !payee.isBlank()) {
                // Core's platform part: Bukkit.getOfflinePlayerIfCached is Paper API, Spigot has no such method
                org.bukkit.OfflinePlayer to = core.compat().platform().getOfflinePlayerIfCached(payee.strip());
                boolean deposited = false;
                try {
                    var result = to == null ? null : economy.deposit(to, fare);
                    deposited = result != null && result.successful();
                } catch (RuntimeException failure) {
                    java.util.logging.Logger.getLogger("VystormRails").warning("Fare deposit failed: " + failure);
                }
                if (!deposited) {
                    try { fares.recordPayout(player.getUniqueId(), payee, fare, station, worldId(cart)); }
                    catch (IOException failure) { java.util.logging.Logger.getLogger("VystormRails").severe("Cannot write payout record: " + failure); }
                    java.util.logging.Logger.getLogger("VystormRails").severe("Outstanding fare payout: rider=" + player.getUniqueId()
                            + " amount=" + fare + " station=" + station + " payee=" + payee);
                }
            }
            pauseSpeedometer(player);
            core.compat().platform().sendActionBar(player, lang.component(player, "fare.paid", "fare", economy.format(fare), "station", station));
        }
    }

    private double dayTicketPrice() { double p = getConfig().getDouble("fares.day-ticket", 50); return Double.isFinite(p) ? Math.max(0, p) : 50; }

    /**
     * What the station view of the panel and the station chest show (1.23.0): the departures when scheduled lines are
     * on, the fare and the day ticket when fares are on and the player may buy tickets. Null when there is nothing.
     */
    RailsPanel.Board board(Player player, String station) {
        List<TrainLines.Departure> departures = lines != null && RailSwitches.on(getConfig(), RailSwitches.LINES)
                ? lines.board(player.getWorld().getUID(), station, System.currentTimeMillis()) : null;
        boolean tickets = faresEnabled() && (economy() != null || dayTicketPrice() == 0) && player.hasPermission("vystormrails.ticket");
        if (departures == null && !tickets) return null;
        var economy = economy();
        double fare = tickets ? fares.fare(worldId(player), station) : 0;
        long now = System.currentTimeMillis(), until = tickets ? fares.ticket(player.getUniqueId(), now) : 0;
        return new RailsPanel.Board(departures, tickets,
                fare <= 0 ? null : economy == null ? String.valueOf(fare) : economy.format(fare),
                economy == null ? "0" : economy.format(dayTicketPrice()),
                until > 0 ? Math.max(1, (until - now + 3_599_999) / 3_600_000) : 0, until, until > 0 || !player.hasPermission("vystormrails.fare.free"));
    }

    /** {@code /rails ticket [buy]}: shows the day ticket or buys one. */
    void confirmTicket(Player player, Runnable back) {
        if (!faresEnabled()) { lang.send(player, RailSwitches.OFF); return; }
        if (!player.hasPermission("vystormrails.ticket")) return;
        long now = System.currentTimeMillis();
        long prior = fares.ticket(player.getUniqueId(), now);
        if (prior == 0 && player.hasPermission("vystormrails.fare.free")) { lang.send(player, "rail-free-rider"); return; }
        double price = dayTicketPrice();
        var economy = economy();
        if (economy == null && price > 0) { lang.send(player, "fare.no-economy"); return; }
        if (fares.all(worldId(player)).values().stream().noneMatch(amount -> amount > 0)) lang.send(player, "fare.list-none");
        String formatted = economy == null ? "0" : economy.format(price);
        String expiry = ticketQuoteTime(Math.max(now, prior) + 86_400_000L);
        core.dialogs().confirm(owner, player, lang.plain(player, "panel-buy-ticket"),
                lang.plain(player, "rails-ticket-quote", "price", formatted, "expiry", expiry), () -> {
                    if (!player.hasPermission("vystormrails.use") || !player.hasPermission("vystormrails.ticket") || !faresEnabled()) return;
                    if (price != dayTicketPrice() || prior != fares.ticket(player.getUniqueId(), System.currentTimeMillis())) {
                        confirmTicket(player, back);
                        return;
                    }
                    ticket(player, true);
                    back.run();
                }, back, p -> p.isOnline() && p.hasPermission("vystormrails.use") && p.hasPermission("vystormrails.ticket") && faresEnabled());
    }

    void ticket(Player player, boolean buy) {
        if (!faresEnabled()) { lang.send(player, RailSwitches.OFF); return; }
        var economy = economy();
        long now = System.currentTimeMillis();
        long until = fares.ticket(player.getUniqueId(), now);
        if (!buy) {
            if (until == 0 && economy == null && dayTicketPrice() > 0) { lang.send(player, "fare.no-economy"); return; }
            if (until > now && until-now < 3_600_000L) showExpiry(player, until, now);
            else if (until > 0) lang.send(player, "fare.ticket-valid", "hours", Math.max(1, (until - now + 3_599_999) / 3_600_000));
            else lang.send(player, "fare.ticket-none", "price", economy == null ? "0" : economy.format(dayTicketPrice()));
            return;
        }
        if (until == 0 && player.hasPermission("vystormrails.fare.free")) { lang.send(player, "rail-free-rider"); return; }
        double price = dayTicketPrice();
        if (price > 0 && economy == null) { lang.send(player, "fare.no-economy"); return; }
        if (price > 0 && (!economy.has(player, price) || !economy.withdraw(player, price).successful())) { lang.send(player, "fare.too-poor", "price", economy.format(price)); return; }
        try { until = fares.buy(player.getUniqueId(), now, 24); }
        catch (java.io.IOException failure) {
            if (price > 0) economy.deposit(player, price);
            getLogger().warning("fares.yml not saved: " + failure.getMessage()); lang.send(player, "fare.storage"); return;
        }
        lang.send(player, "fare.ticket-bought", "price", price > 0 ? economy.format(price) : "0", "hours", Math.max(1, (until - now + 3_599_999) / 3_600_000));
    }

    /** {@code /rails fare [station] [amount|off]}: lists fares or sets one (admins). */
    List<String> stationNames(Player player) {
        return network(player.getWorld()).stations().stream().map(Network.Station::name).filter(n -> !n.isBlank()).distinct().toList();
    }

    boolean saved(Player player, String name) {
        return Favorites.read(player, player.getWorld().getUID()).stream().anyMatch(name::equalsIgnoreCase);
    }

    void lineMenu(Player player) {
        if (activeLines() != null && player.hasPermission("vystormrails.train")) new LineEditor(this, player).open();
    }

    void editFare(Player player, String station, Runnable back) {
        UUID world = player.getWorld().getUID();
        if (fares == null || !player.hasPermission("vystormrails.fare")) return;
        core.dialogs().prompt(owner, player, lang.plain(player, "rails-edit-fare"), station,
                String.valueOf(fares.fare(world, station)), amount -> {
                    if (world.equals(player.getWorld().getUID()) && player.hasPermission("vystormrails.fare")
                            && favoriteStation(player, station) != null) fare(player, station, amount.strip());
                    back.run();
                }, back, p -> p.isOnline() && world.equals(p.getWorld().getUID()) && p.hasPermission("vystormrails.use") && p.hasPermission("vystormrails.fare"));
    }

    List<String> fareStations(CommandSender sender) {
        List<String> names = new ArrayList<>();
        if (sender instanceof Player p) names.addAll(stationNames(p));
        if (fares != null) names.addAll(fares.all(sender instanceof Player player ? worldId(player) : null).keySet());
        return names.stream().distinct().toList();
    }

    void fareCommand(CommandSender sender, String input) {
        String station = input == null ? null : input.strip(), amount = null;
        List<String> names = station == null ? List.of() : fareStations(sender);
        if (station != null && names.stream().noneMatch(station::equalsIgnoreCase)) {
            int split = station.lastIndexOf(' ');
            if (split > 0) {
                String tail = station.substring(split + 1);
                if (tail.equalsIgnoreCase("off") || tail.matches("[-+0-9.,].*")
                        || names.stream().anyMatch(station.substring(0, split)::equalsIgnoreCase)) {
                    amount = tail;
                    station = station.substring(0, split).strip();
                }
            }
        }
        fare(sender, station, amount);
    }

    void fare(org.bukkit.command.CommandSender sender, String station, String amountText) {
        if (fares == null) { lang.send(sender, "fare.storage"); return; }
        UUID world = sender instanceof Player player ? worldId(player) : null;
        var economy = economy();
        if (station == null) {
            if (fares.all(world).isEmpty()) { lang.send(sender, "fare.list-none"); return; }
            fares.all(world).forEach((name, amount) -> lang.send(sender, "fare.row", "station", name, "fare", economy == null ? String.valueOf(amount) : economy.format(amount)));
            return;
        }
        if (amountText == null) { lang.send(sender, "fare.row", "station", station, "fare", economy == null ? String.valueOf(fares.fare(world, station)) : economy.format(fares.fare(world, station))); return; }
        double amount;
        if (amountText.equalsIgnoreCase("off") || amountText.equals("0")) amount = 0;
        else try { amount = Double.parseDouble(amountText.replace(',', '.')); } catch (NumberFormatException bad) { lang.send(sender, "fare.usage"); return; }
        if (!Double.isFinite(amount) || amount < 0 || amount > 1_000_000) { lang.send(sender, "fare.usage"); return; }
        try { fares.set(world, station, amount); }
        catch (java.io.IOException failure) { lang.send(sender, "fare.storage"); return; }
        lang.send(sender, amount > 0 ? "fare.set" : "fare.cleared", "station", station, "fare", economy == null ? String.valueOf(amount) : economy.format(amount));
    }

    private void launch(Minecart cart, BlockFace direction, double speed) {
        if (direction == null) return;
        double value = Double.isNaN(speed) || speed <= 0 ? Math.max(cart.getMaxSpeed(), defaultSpeed) : Math.min(speed, cap);
        if (!Double.isNaN(speed) && speed > 0) cart.setMaxSpeed(Math.max(cart.getMaxSpeed(), value));
        cart.setVelocity(direction.getDirection().multiply(value));
    }

    private void saveWait(Minecart cart, Hold hold) {
        if (hold.direction() == null) return;
        cart.getPersistentDataContainer().set(WAIT, PersistentDataType.STRING,
                hold.until() + "|" + hold.direction() + "|" + hold.speed() + "|" + (hold.station() == null ? "" : hold.station()));
    }

    public void loadedWaits(org.bukkit.event.world.EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) if (entity instanceof Minecart cart) restoreWait(cart);
    }

    private void restoreWait(Minecart cart) {
        var data = cart.getPersistentDataContainer();
        String saved = data.get(WAIT, PersistentDataType.STRING);
        if (saved == null) return;
        try {
            String[] fields = saved.split("\\|", 4);
            Hold hold = new Hold(Long.parseLong(fields[0]), BlockFace.valueOf(fields[1]), Double.parseDouble(fields[2]),
                    fields[3].isEmpty() ? null : fields[3]);
            if (hold.until() < 0 || !Track.horizontal(hold.direction()) || !Double.isFinite(hold.speed()) || hold.speed() <= 0)
                throw new IllegalArgumentException();
            holds.put(cart.getUniqueId(), hold);
        } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) { data.remove(WAIT); }
    }

    /**
     * Every tick: each held cart counts down on its own thread (1.27.0, Folia); on Paper, Purpur and Spigot at once,
     * one cart after the other as before.
     */
    private void tickHolds() {
        if (holds.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (UUID id : List.copyOf(holds.keySet())) {
            Entity entity = getServer().getEntity(id);
            if (!(entity instanceof Minecart cart) || !cart.isValid()) { holds.remove(id); forgetHeld(id); continue; }
            work().cart(cart, new RegionWork.Key("hold", id), () -> tickHold(cart, now), () -> { holds.remove(id); forgetHeld(id); });
        }
        if (platformWaits != null && !platformWaits.isEmpty()) platformWaits.keySet().retainAll(holds.keySet());
        if (heldAt != null && !heldAt.isEmpty()) heldAt.keySet().retainAll(holds.keySet());
    }

    private void forgetHeld(UUID id) { if (heldAt != null) heldAt.remove(id); }

    /** One tick of one held cart, on the cart's thread. */
    private void tickHold(Minecart cart, long now) {
        UUID id = cart.getUniqueId();
        Hold hold = holds.get(id);
        if (hold == null) return;
        if (!cart.isValid()) { holds.remove(id); forgetHeld(id); return; }
        if (heldAt != null) heldAt.put(id, standingAt(cart.getLocation()));
        if (signsOff && TrainLines.assigned(cart)) { cart.setVelocity(new Vector()); return; }
        if (now < hold.until()) {
            cart.setVelocity(new Vector());
            long left = (hold.until() - now + 999) / 1000;
            if (now / 50 % 20 == 0)
                for (Entity rider : trainPassengers(cart))
                    if (rider instanceof Player player) core.compat().platform().sendActionBar(player, left >= 180
                            ? lang.component(player, "rail-time", "time", clockTime(hold.until()), "wait", waitText(player, left))
                            : lang.component(player, "station-countdown", "seconds", Long.toString(left)));
            return;
        }
        if (hold.station() != null && platformTaken(cart, now)) { cart.setVelocity(new Vector()); return; }
        holds.remove(id);
        forgetHeld(id);
        if (platformWaits != null) platformWaits.remove(id);
        cart.getPersistentDataContainer().remove(WAIT);
        if (!Track.horizontal(hold.direction()) || (activeLines() != null && !activeLines().depart(cart))) return;
        if (hold.station() != null)
            for (Minecart member : trainCars(cart)) chargeFares(member, hold.station());
        launch(cart, hold.direction(), hold.speed());
        announceNextStop(cart);
        for (Entity rider : trainPassengers(cart))
            if (rider instanceof Player player && !quiet(player)) player.playSound(player.getLocation(), Sound.ENTITY_MINECART_RIDING, 0.4f, 1.4f);
    }

    /**
     * Free platforms (1.27.0): true while another cart still stands at the station this cart heads for next (its line's
     * next stop or its destination). The riders see why in the action bar; after stations.max-platform-wait-seconds the
     * cart leaves anyway.
     */
    private boolean platformTaken(Minecart cart, long now) {
        if (!waitForPlatform || platformWaits == null || holds.size() < 2 || !flags.allowed(RAIL_SIGNS, cart.getLocation())) return false;
        String dest = destination(cart);
        if (dest == null) return false;
        Location at = cart.getLocation();
        Network directory = network(cart.getWorld());
        Long pinned = selectedPlatform(cart, dest);
        Network.Station target = pinned == null ? directory.nearest(dest, at.getBlockX(), at.getBlockZ()) : directory.stationAt(pinned);
        if (target == null) return false;
        long platform = Network.pack(target.x(), target.y(), target.z());
        Map<UUID, Long> standing = new HashMap<>(), heading = new HashMap<>();
        for (UUID id : holds.keySet()) {
            Entity held = getServer().getEntity(id);
            if (!(held instanceof Minecart) || !held.isValid()) continue;
            if (RegionWork.mine(held)) { if (held.getWorld().equals(cart.getWorld())) standing.put(id, standingAt(held.getLocation())); }
            else if (heldAt != null && heldAt.get(id) instanceof Long rail && cart.getWorld().equals(held.getWorld())) standing.put(id, rail); // Folia: another region
        }
        platformWaits.forEach((id, wait) -> heading.put(id, wait[0]));
        long[] wait = platformWaits.get(cart.getUniqueId());
        if (wait == null || wait[0] != platform) wait = new long[] {platform, now};
        java.util.Set<UUID> train = new java.util.HashSet<>();
        for (Minecart member : trainCars(cart)) train.add(member.getUniqueId());
        if (!Platforms.mustWait(cart.getUniqueId(), platform, standing, heading, train, now - wait[1], platformWaitMillis)) return false;
        platformWaits.put(cart.getUniqueId(), wait);
        if (now / 50 % 20 == 0)
            for (Entity rider : trainPassengers(cart))
                if (rider instanceof Player player) {
                    pauseSpeedometer(player);
                    core.compat().platform().sendActionBar(player, lang.component(player, "platform-taken", "station", target.name()));
                }
        return true;
    }

    /** The rail a stopped cart stands on: stations centre carts on their rail, a cart is never a block above it. */
    static long standingAt(Location at) {
        return Network.pack(at.getBlockX(), (int) Math.floor(at.getY() + 0.01), at.getBlockZ());
    }

    /**
     * 1.27.0: every second the chunks of the carts on scheduled lines get plugin chunk tickets, so a line runs on while
     * nobody is near; with lines or keep-chunks-loaded switched off every ticket goes and nothing is loaded at the next start.
     */
    private void tickLineChunks() {
        if (lineChunks == null) return;
        TrainLines active = activeLines();
        if (active == null || !keepLineChunks) {
            if (lineChunks.held() > 0) lineChunks.release();
            java.util.Set<LineChunks.Spot> none = lineChunks.clearSaved();
            if (none != null) { byte[] bytes = LineChunks.encode(none); tasks.async(() -> lineChunks.write(bytes)); }
            return;
        }
        List<Minecart> running = new ArrayList<>(active.candidates());
        running.sort(java.util.Comparator.comparing(Minecart::getUniqueId));
        // Each line cart reports where its train is on its own thread (Folia); the tickets move on the global thread
        // once every report is in. On Paper, Purpur and Spigot all of it runs at once, in this tick.
        java.util.concurrent.atomic.AtomicInteger open = new java.util.concurrent.atomic.AtomicInteger(running.size() + 1);
        Runnable reported = () -> { if (open.decrementAndGet() == 0) work().global(() -> moveLineChunks(running)); };
        for (Minecart cart : running) {
            UUID id = cart.getUniqueId();
            boolean handed = work().cart(cart, new RegionWork.Key("line", id), () -> {
                try { reportLineCart(active, cart); } finally { reported.run(); }
            }, () -> { lineReports.remove(id); reported.run(); });
            if (!handed) reported.run(); // its last report is still on the way: the one before counts
        }
        reported.run();
    }

    /** Where a line cart's train was at its last report: the ids of its cars and their positions and headings. */
    private record LineReport(List<UUID> cars, List<LineChunks.Car> positions) {}
    private final Map<UUID, LineReport> lineReports = new java.util.concurrent.ConcurrentHashMap<>();

    /** On the cart's thread: its train's cars as {@link LineChunks.Car}s, or nothing when it left its line. */
    private void reportLineCart(TrainLines active, Minecart cart) {
        if (!cart.isValid() || !active.bound(cart)) { lineReports.remove(cart.getUniqueId()); return; }
        List<UUID> ids = new ArrayList<>();
        List<LineChunks.Car> train = new ArrayList<>();
        for (Minecart member : trainCars(cart)) {
            ids.add(member.getUniqueId());
            Location at = member.getLocation();
            Vector velocity = member.getVelocity();
            Hold hold = holds.get(member.getUniqueId());
            if (velocity.lengthSquared() < 1.0E-4 && hold != null && hold.direction() != null) velocity = hold.direction().getDirection();
            train.add(new LineChunks.Car(member.getWorld().getUID(), at.getX(), at.getZ(), velocity.getX(), velocity.getZ()));
        }
        lineReports.put(cart.getUniqueId(), new LineReport(ids, train));
    }

    /** On the global thread: the tickets follow the reported trains, served in the order of their carts' ids. */
    private void moveLineChunks(List<Minecart> running) {
        if (lineChunks == null) return;
        List<List<LineChunks.Car>> carts = new ArrayList<>();
        java.util.Set<UUID> seen = new java.util.HashSet<>(), listed = new java.util.HashSet<>();
        for (Minecart cart : running) {
            UUID id = cart.getUniqueId();
            listed.add(id);
            LineReport report = lineReports.get(id);
            if (report == null || !seen.add(id)) continue;
            seen.addAll(report.cars());
            carts.add(report.positions());
        }
        lineReports.keySet().retainAll(listed);
        java.util.Set<LineChunks.Spot> save = lineChunks.update(LineChunks.wanted(carts, maxKeptCarts), System.currentTimeMillis());
        if (save != null) { byte[] bytes = LineChunks.encode(save); tasks.async(() -> lineChunks.write(bytes)); }
    }

    /** 1.27.0: riders of a cart on a scheduled line see its next stop in the action bar when it leaves a station. */
    private void announceNextStop(Minecart cart) {
        if (!announceNextStop || !scheduledTrain(cart)) return;
        String next = destination(cart);
        if (next == null || next.isBlank()) return;
        for (Entity rider : trainPassengers(cart))
            if (rider instanceof Player player) {
                pauseSpeedometer(player);
                core.compat().platform().sendActionBar(player, lang.component(player, "next-stop", "station", next));
            }
    }

    private void pauseSpeedometer(Player player) {
        if (noticeUntil != null) noticeUntil.put(player.getUniqueId(), System.currentTimeMillis() + 3500);
    }

    private boolean quiet(Player player) {
        return player.getPersistentDataContainer() != null && player.getPersistentDataContainer().has(QUIET, PersistentDataType.BYTE);
    }

    private void preference(Player player, String option) {
        if (option == null) { info(player); return; }
        if (off(player, RailSwitches.INFO)) return;
        if ("claim".equalsIgnoreCase(option)) { claim(player); return; }
        NamespacedKey key;
        if ("quiet".equalsIgnoreCase(option)) key = QUIET;
        else if ("speedometer".equalsIgnoreCase(option)) key = HIDE_SPEED;
        else if ("park".equalsIgnoreCase(option)) key = PARK;
        else { lang.send(player, "rail-options"); return; }
        var data = player.getPersistentDataContainer();
        boolean active = !data.has(key, PersistentDataType.BYTE);
        if (active) data.set(key, PersistentDataType.BYTE, (byte) 1); else data.remove(key);
        boolean enabled = key.equals(HIDE_SPEED) ? !active : active;
        lang.send(player, "rail-option", "option", option, "state", enabled ? "✓" : "✗");
    }

    private void tickSpeedometer() {
        if (!speedometer) return;
        for (Player player : getServer().getOnlinePlayers())
            work().cart(player, new RegionWork.Key("speedometer", player.getUniqueId()), () -> showSpeed(player), null);
    }

    /** The speedometer of one rider, on his thread. */
    private void showSpeed(Player player) {
        {
            if (!(player.getVehicle() instanceof Minecart cart) || holds.containsKey(cart.getUniqueId())) return;
            if (player.getPersistentDataContainer().has(HIDE_SPEED, PersistentDataType.BYTE)
                    || noticeUntil.getOrDefault(player.getUniqueId(), 0L) > System.currentTimeMillis()) return;
            double speed = cart.getVelocity().length();
            if (speed < 0.02) return;
            String dest = destination(cart), kmh = Integer.toString(Track.kmh(speed)), max = Integer.toString(Track.kmh(cart.getMaxSpeed()));
            Location at = cart.getLocation();
            Network.Station target = null;
            if (dest != null) {
                Network directory = network(cart.getWorld());
                Long pinned = selectedPlatform(cart, dest);
                target = pinned == null ? directory.nearest(dest, at.getBlockX(), at.getBlockZ()) : directory.stationAt(pinned);
            }
            core.compat().platform().sendActionBar(player, dest == null ? lang.component(player, "speedometer", "kmh", kmh, "max", max)
                    : target == null ? lang.component(player, "speedometer-dest", "kmh", kmh, "max", max, "dest", dest)
                    : lang.component(player, "speedometer-dest-distance", "kmh", kmh, "max", max, "dest", dest,
                            "distance", Integer.toString(Network.distance(target, at.getBlockX(), at.getBlockZ()))));
        }
    }

    // ---- signs ----------------------------------------------------------------------------------------------------

    /** Signs for a rail: two blocks below it, or on a side of the block that carries it. */
    private List<RailSign> signs(Block rail) {
        return signsOff ? List.of() : signs(rail, false);
    }

    int oldHeaderCount() { return oldSigns.size(); }

    void indexSign(Block block) {
        Block rail = railForSign(block);
        if (rail == null || !loaded(rail) || !isRail(rail.getType())) return;
        sign(block).filter(sign -> sign.kind() == RailSign.Kind.STATION).ifPresent(sign ->
                network(rail.getWorld()).station(new Network.Station(sign.text(), rail.getX(), rail.getY(), rail.getZ())));
    }

    private List<RailSign> actingSigns(Block rail) {
        return signs(rail, true);
    }

    private List<RailSign> signs(Block rail, boolean acting) {
        if (acting && signsOff) return List.of();   // signs.enabled false (1.21.0): no sign acts on carts
        List<RailSign> found = new ArrayList<>(1);
        Block support = rail.getRelative(BlockFace.DOWN);
        addSign(found, support.getRelative(BlockFace.DOWN), acting);
        for (BlockFace face : new BlockFace[] {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST}) {
            Block side = support.getRelative(face);
            if (loaded(side) && side.getBlockData() instanceof org.bukkit.block.data.type.WallSign wall && wall.getFacing() == face) addSign(found, side, acting);
        }
        return found;
    }

    private void addSign(List<RailSign> found, Block block, boolean acting) {
        sign(block).filter(sign -> !acting || flags.allowed(RAIL_SIGNS, block.getLocation())).ifPresent(found::add);
    }

    private Optional<RailSign> sign(Block block) {
        if (!loaded(block)) return Optional.empty();
        SignKey key = SignKey.of(core.compat().platform(), block);
        Optional<RailSign> cached = signCache.get(key);
        if (cached != null) return cached;
        Optional<RailSign> parsed = Optional.empty();
        if (core.compat().platform().getState(block, false) instanceof Sign sign) {
            String[] text = SignText.plainLines(sign.getSide(Side.FRONT));
            String first = text[0].strip();
            boolean old = acceptedHeaders != null && acceptedHeaders.contains(first);
            if (old) oldSigns.add(key);
            if (!old && oldSigns != null) oldSigns.remove(key);
            parsed = Optional.ofNullable(RailSign.parse(old ? first : header, text));
        }
        if (signCache.size() > 50_000) signCache.clear();
        signCache.put(key, parsed);
        return parsed;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        signCache.remove(SignKey.of(core.compat().platform(), event.getBlock()));
        if (signsOff) return;
        String first = PlainTextComponentSerializer.plainText().serialize(Optional.ofNullable(SignText.line(event, 0)).orElse(Component.empty())).strip();
        if (!header.equalsIgnoreCase(first) && !acceptedHeaders.contains(first)) return;
        Player player = event.getPlayer();
        if (!player.hasPermission("vystormrails.sign")) {
            event.setCancelled(true);
            lang.send(player, "sign-denied");
            return;
        }
        String[] text = new String[4];
        for (int i = 0; i < 4; i++) text[i] = PlainTextComponentSerializer.plainText().serialize(Optional.ofNullable(SignText.line(event, i)).orElse(Component.empty()));
        Block rail = railForSign(event.getBlock());
        if (event.getSide() == Side.BACK || rail == null || !isRail(rail.getType())) {
            lang.send(player, "rail-sign-placement");
            return;
        }
        text[0] = header;
        RailSign sign = RailSign.parse(header, text);
        String action = text[1].strip().toLowerCase(Locale.ROOT);
        if (action.equals("switch") || action.equals("junction")) {
            for (int i = 2; i < 4; i++) for (String rule : text[i].split("[,;]")) {
                if (rule.isBlank()) continue;
                int colon = rule.lastIndexOf(':');
                if (colon < 1 || rule.substring(0, colon).isBlank() || Track.direction(rule.substring(colon + 1)) == null) {
                    event.setCancelled(true);
                    lang.send(player, "rail-sign-value", "line", i + 1, "value", rule, "syntax", "Central:e, *:w");
                    return;
                }
            }
        }
        if (sign == null) {
            String syntax = switch (action) {
                case "speed" -> "60km/h | reset";
                case "station", "halt" -> "0–600 s";
                case "dest", "destination" -> "Central";
                case "freight", "cargo" -> "load | unload | both [n/e/s/w]";
                default -> null;
            };
            if (syntax == null) lang.send(player, "sign-invalid");
            else {
                int line = (action.equals("freight") || action.equals("cargo"))
                        && RailSign.parse(header, new String[]{header, action, text[2], ""}) != null ? 4 : 3;
                lang.send(player, "rail-sign-value", "line", line, "value", text[line-1], "syntax", line == 4 ? "0–60 s" : syntax);
            }
            return;
        }
        SignText.line(core.compat().platform(), event, 0, lang.component(player, "sign-header", "header", header));
        if (sign.kind() == RailSign.Kind.STATION)
            network(rail.getWorld()).station(new Network.Station(sign.text(), rail.getX(), rail.getY(), rail.getZ()));
        if (sign.kind() == RailSign.Kind.STATION || sign.kind() == RailSign.Kind.FREIGHT) {
            RailSign.Kind conflict = sign.kind() == RailSign.Kind.STATION ? RailSign.Kind.FREIGHT : RailSign.Kind.STATION;
            if (signs(rail).stream().anyMatch(other -> other.kind() == conflict)) lang.send(player, "rail-stop-conflict");
        }
        if (sign.kind() == RailSign.Kind.FREIGHT) {
            var inventory = freightContainer(rail, sign.direction());
            if (inventory == null) lang.send(player, "rail-no-container");
            else {
                if (!sign.text().equals("unload") && java.util.Arrays.stream(inventory.getStorageContents()).allMatch(stack -> stack == null || stack.getAmount() == 0)) lang.send(player, "rail-container-empty");
                if (!sign.text().equals("load") && java.util.Arrays.stream(inventory.getStorageContents())
                        .allMatch(stack -> stack != null && stack.getAmount() >= Math.min(inventory.getMaxStackSize(), stack.getMaxStackSize())))
                    lang.send(player, "rail-container-full");
            }
            if (inventory != null && inventory.getLocation() != null) {
                Location at = inventory.getLocation();
                lang.send(player, "rail-container", "container", inventory.getType().name(), "position",
                        at.getBlockX() + ", " + at.getBlockY() + ", " + at.getBlockZ());
            }
        }
        String detail = switch (sign.kind()) {
            case STATION -> " " + sign.text() + " " + (sign.direction() == null ? "→" : sign.direction().name()) + " (" + sign.seconds() + " s, 0–600 s)";
            case FREIGHT -> " " + (sign.text().equals("both") ? "unload → load" : sign.text()) + " ≤ " + Math.clamp(getConfig().getInt("freight.items-per-stop", 256), 1, 3456) + " (" + sign.seconds() + " s, 0–60 s)";
            default -> "";
        };
        lang.send(player, "sign-created", "action", sign.kind().name().toLowerCase(Locale.ROOT) + detail);
        Block changed = event.getBlock();
        tasks.region(changed.getLocation(), () -> signCache.remove(SignKey.of(core.compat().platform(), changed)));
    }

    /**
     * Block break and place go through Core's stages, so Core decides when they run among all Vystorm plugins. Both
     * only keep the rail network and the sign cache up to date: OBSERVE, the final outcome, never a cancelled event.
     */
    void handleBlockEvents(EventStages stages) {
        stages.handle(owner, BlockBreakEvent.class, EventStage.OBSERVE, this::onBreak);
        stages.handle(owner, BlockPlaceEvent.class, EventStage.OBSERVE, this::onPlace);
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        SignKey broken = SignKey.of(core.compat().platform(), block);
        signCache.remove(broken);
        oldSigns.remove(broken);
        if (isRail(block.getType())) {
            boolean surviving = false;
            World world = block.getWorld();
            for (int y = world.getMinHeight(); y < world.getMaxHeight() && !surviving; y++)
                surviving = y != block.getY() && isRail(world.getBlockAt(block.getX(), y, block.getZ()).getType());
            if (!surviving) network(world).remove(block.getX(), block.getZ());
            routes.clear();
        }
        Block rail = railForSign(block);
        if (rail != null) tasks.region(block.getLocation(), () -> {
            signCache.remove(SignKey.of(core.compat().platform(), block));
            if (!loaded(rail)) return;
            Network directory = network(rail.getWorld());
            for (RailSign remaining : signs(rail, false)) if (remaining.kind() == RailSign.Kind.STATION) {
                directory.station(new Network.Station(remaining.text(), rail.getX(), rail.getY(), rail.getZ()));
                return;
            }
            directory.removeStation(rail.getX(), rail.getY(), rail.getZ());
        });
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlock();
        signCache.remove(SignKey.of(core.compat().platform(), block));
        if (isRail(block.getType())) { network(block.getWorld()).add(block.getX(), block.getZ()); routes.clear(); }
    }

    /** The rail a sign belongs to: two blocks above a standing sign, above the block a wall sign hangs on; null otherwise. */
    static Block railForSign(Block sign) {
        if (sign.getBlockData() instanceof org.bukkit.block.data.type.WallSign wall) return sign.getRelative(wall.getFacing().getOppositeFace()).getRelative(BlockFace.UP);
        if (sign.getBlockData() instanceof org.bukkit.block.data.type.Sign) return sign.getRelative(BlockFace.UP, 2);
        return null;
    }

    // ---- network map ----------------------------------------------------------------------------------------------

    Lang lang() { return lang; }

    Network network(World world) {
        return networks.computeIfAbsent(world.getUID(), uid -> {
            Path file = networkFile(uid);
            if (Files.isRegularFile(file)) {
                Network read = Network.read(file, getLogger()::severe);
                if (read != null) return read;
                brokenNetworks.add(uid); // never save over the unreadable map
            }
            return new Network();
        });
    }

    private Path networkFile(UUID world) { return getDataFolder().toPath().resolve("network").resolve(world + ".bin"); }

    private void saveNetworks(boolean async) {
        for (var entry : networks.entrySet()) {
            if (!entry.getValue().dirty() || brokenNetworks.contains(entry.getKey())) continue;
            Network network = entry.getValue();
            byte[] bytes = network.save();
            long revision = network.revision();
            Path file = networkFile(entry.getKey());
            Runnable write = () -> {
                try { network.write(core.data().files(), file, revision, bytes); }
                catch (IOException failed) { getLogger().warning("Could not save " + file.getFileName() + ": " + failed.getMessage()); }
            };
            if (async) runAsync(write); else write.run();
        }
    }

    /** File work off the server threads. */
    void runAsync(Runnable write) { tasks.async(write); }

    /**
     * Loaded station signs must still match; removed stations are forgotten and renamed ones refreshed. A station in
     * another region (Folia) counts like an unloaded one: the map is trusted.
     */
    boolean stationStillThere(World world, Network.Station station) {
        if (!RegionWork.mine(world, station.x() >> 4, station.z() >> 4) || !world.isChunkLoaded(station.x() >> 4, station.z() >> 4)) return true;
        for (RailSign sign : signs(world.getBlockAt(station.x(), station.y(), station.z()), false))
            if (sign.kind() == RailSign.Kind.STATION) {
                if (!sign.text().equals(station.name())) {
                    network(world).station(new Network.Station(sign.text(), station.x(), station.y(), station.z()));
                    return false;
                }
                return true;
            }
        network(world).removeStation(station.x(), station.y(), station.z());
        return false;
    }

    private NamespacedKey personalKey(Player player) {
        return new NamespacedKey(owner, "dest_" + player.getWorld().getUID());
    }

    String destination(Player player) {
        if (destinationsOff) return null;
        var data = player.getPersistentDataContainer();
        var key = personalKey(player);
        String legacy = data.get(destKey, PersistentDataType.STRING);
        if (legacy != null) {
            if (!data.has(key, PersistentDataType.STRING)) data.set(key, PersistentDataType.STRING, legacy);
            data.remove(destKey);
        }
        return data.get(key, PersistentDataType.STRING);
    }

    /** The named station closest to the player in their world, or null when there is none. */
    Network.Station nearestStation(Player player) {
        World world = player.getWorld();
        Network network = network(world);
        Network.Station station;
        while ((station = network.nearest(player.getLocation().getBlockX(), player.getLocation().getBlockZ())) != null && !stationStillThere(world, station)) { }
        return station;
    }

    /** Sets or (null) clears the player's destination and that of the cart they ride. */
    void setDestination(Player player, String dest) {
        if (off(player, RailSwitches.DESTINATIONS)) return;
        pauseSpeedometer(player);
        Minecart cart = player.getVehicle() instanceof Minecart riding ? riding : null;
        player.getPersistentDataContainer().remove(platformKey(player));
        if (cart != null && !scheduledTrain(cart)) cartDestination(cart, dest);
        player.getPersistentDataContainer().remove(destKey);
        if (dest == null) {
            player.getPersistentDataContainer().remove(personalKey(player));
            lang.send(player, "dest-cleared");
            return;
        }
        player.getPersistentDataContainer().set(personalKey(player), PersistentDataType.STRING, dest);
        lang.send(player, "dest-set", "dest", dest);
    }

    // ---- carts and riders -----------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCartPlace(EntityPlaceEvent event) {
        if (event.getEntity() instanceof Minecart cart && event.getPlayer() != null)
            cart.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, event.getPlayer().getUniqueId().toString());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEnter(VehicleEnterEvent event) {
        if (!(event.getVehicle() instanceof Minecart cart) || !(event.getEntered() instanceof Player player)) return;
        if (holds != null) {
            for (Minecart member : trainCars(cart)) {
                Hold hold = holds.get(member.getUniqueId());
                if (hold != null && hold.station() != null) { previewFare(player, cart, hold.station(), hold.until()); break; }
            }
        }
        if (scheduledTrain(cart)) return;
        String dest = destination(player);
        if (dest != null) {
            cartDestination(cart, dest);
            Long platform = player.getPersistentDataContainer().get(platformKey(player), PersistentDataType.LONG);
            if (platform != null) pinCart(cart, platform);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExit(VehicleExitEvent event) {
        if (!returnOnExit || !(event.getVehicle() instanceof RideableMinecart cart) || !(event.getExited() instanceof Player player)) return;
        if (!survival(player) || !player.hasPermission("vystormrails.use") || !ownedBy(cart, player) || trains.coupled(cart.getUniqueId())) return;
        if (player.getPersistentDataContainer().has(PARK, PersistentDataType.BYTE) || scheduled(cart) || !flags.allowed(CART_RETURN, player, cart.getLocation())) return;
        tasks.entity(cart, () -> {
            if (cart.isValid() && !scheduled(cart) && !trains.coupled(cart.getUniqueId()) && cart.getPassengers().isEmpty() && player.isOnline()) {
                holds.remove(cart.getUniqueId());
                returnCart(cart, player.getUniqueId(), RegionWork.mine(player) ? player : null); // Folia: walked into another region: claim later
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDestroy(VehicleDestroyEvent event) {
        if (!returnOnBreak || !(event.getVehicle() instanceof RideableMinecart cart) || !(event.getAttacker() instanceof Player player)) return;
        if (!survival(player) || !player.hasPermission("vystormrails.use")) return;
        if (!flags.allowedOrTell(CART_RETURN, player, cart.getLocation())) return;
        event.setCancelled(true);
        cart.eject();
        holds.remove(cart.getUniqueId());
        returnCart(cart, player.getUniqueId(), player);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCollide(VehicleEntityCollisionEvent event) {
        if (!(event.getVehicle() instanceof Minecart cart)) return;
        Entity other = event.getEntity();
        if (other instanceof Minecart && trains.sameTrain(cart.getUniqueId(), other.getUniqueId())) { event.setCollisionCancelled(true); return; }
        boolean ridden = !cart.getPassengers().isEmpty();
        if (other instanceof Player) {
            if (passPlayers && ridden && flags.allowed(CART_COLLISIONS, cart.getLocation())) { event.setCollisionCancelled(true); event.setPickupCancelled(true); }
            return;
        }
        if (!ridden) {
            if (!emptyPickup && other instanceof LivingEntity && flags.allowed(CART_COLLISIONS, cart.getLocation())) event.setPickupCancelled(true);
            return;
        }
        if (!pushMobs || !(other instanceof LivingEntity living) || other instanceof Minecart) return;
        Vector velocity = cart.getVelocity();
        if (velocity.length() < pushSpeed || !flags.allowed(CART_COLLISIONS, cart.getLocation())) return;
        event.setCollisionCancelled(true);
        event.setPickupCancelled(true);
        Vector side = new Vector(-velocity.getZ(), 0, velocity.getX()).normalize();
        if (side.dot(living.getLocation().toVector().subtract(cart.getLocation().toVector())) < 0) side.multiply(-1);
        living.setVelocity(side.multiply(0.6).add(velocity.clone().multiply(0.5)).setY(0.35));
        if (mobDamage > 0) {
            Entity rider = cart.getPassengers().getFirst();
            living.damage(mobDamage, rider);
        }
    }

    private void collect(Minecart cart) {
        holds.remove(cart.getUniqueId());
        String owner = cart.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (owner != null) try {
            UUID id = UUID.fromString(owner);
            Player ownerOnline = getServer().getPlayer(id);
            returnCart(cart, id, ownerOnline != null && RegionWork.mine(ownerOnline) ? ownerOnline : null); // Folia: elsewhere: claim later
            return;
        } catch (IllegalArgumentException invalidOwner) { getLogger().warning("Unrecognized cart owner: " + owner); }
        Location at = cart.getLocation();
        at.getWorld().dropItemNaturally(at, returnedItem(cart));
        cart.remove();
    }

    private Path returns(UUID ownerId) { return getDataFolder().toPath().resolve("returns").resolve(ownerId.toString()); }

    private void returnCart(Minecart cart, UUID ownerId, Player player) {
        Path folder = returns(ownerId);
        Path pending = folder.resolve(cart.getUniqueId() + ".yml");
        if (Files.isRegularFile(pending)) {
            cart.remove();
            if (player != null) lang.send(player, "rail-claim");
            return;
        }
        if (player != null && survival(player) && player.getInventory().addItem(returnedItem(cart)).isEmpty()) {
            cart.remove();
            player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.4f, 1f);
            return;
        }
        try {
            Files.createDirectories(folder);
            var record = new org.bukkit.configuration.file.YamlConfiguration();
            record.set("material", cartMaterial(cart).name());
            record.set("name", cart.getCustomName());
            core.data().files().write(pending,
                    record.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            cart.remove();
            if (player != null) lang.send(player, "rail-claim");
        } catch (IOException failure) {
            cart.setVelocity(new Vector());
            getLogger().severe("Cart return failed. Cart " + cart.getUniqueId() + " remains at " + cart.getLocation() + ": " + failure);
        }
    }

    public void pendingReturns(org.bukkit.event.player.PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Path folder = returns(player.getUniqueId());
        if (!Files.isDirectory(folder)) return;
        try (var entries = Files.newDirectoryStream(folder, "*.yml")) {
            if (entries.iterator().hasNext()) {
                if (RailSwitches.on(getConfig(), RailSwitches.INFO)) lang.send(player, "rail-claim");
                else claim(player);
            }
        } catch (IOException failure) { getLogger().warning("Cannot check pending returns: " + failure); }
    }

    private void claim(Player player) {
        Path folder = returns(player.getUniqueId());
        if (!Files.isDirectory(folder)) { lang.send(player, "rail-claimed", "count", 0); return; }
        int count = 0;
        try (var entries = Files.newDirectoryStream(folder, "*.yml")) {
            for (Path file : entries) {
                String id = file.getFileName().toString().replace(".yml", "");
                NamespacedKey receipt = new NamespacedKey(owner, "returned/" + UUID.fromString(id));
                var data = player.getPersistentDataContainer();
                if (!data.has(receipt, PersistentDataType.BYTE)) {
                    var yaml = new org.bukkit.configuration.file.YamlConfiguration();
                    yaml.load(file.toFile());
                    Material material = Material.matchMaterial(yaml.getString("material", ""));
                    if (material == null || !material.name().endsWith("MINECART")) throw new IOException("Invalid return " + file.getFileName());
                    ItemStack item = namedCart(material, yaml.getString("name"));
                    if (!player.getInventory().addItem(item).isEmpty()) { lang.send(player, "rail-claim"); break; }
                    data.set(receipt, PersistentDataType.BYTE, (byte) 1);
                    player.saveData();
                    count++;
                }
                Files.delete(file);
                data.remove(receipt);
            }
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException | RuntimeException failure) {
            getLogger().severe("Cannot claim pending carts: " + failure);
        }
        lang.send(player, "rail-claimed", "count", count);
    }

    private static Material cartMaterial(Minecart cart) {
        return switch (cart.getType().name()) {
            case "CHEST_MINECART", "MINECART_CHEST" -> Material.CHEST_MINECART;
            case "FURNACE_MINECART", "MINECART_FURNACE" -> Material.FURNACE_MINECART;
            case "HOPPER_MINECART", "MINECART_HOPPER" -> Material.HOPPER_MINECART;
            case "TNT_MINECART", "MINECART_TNT" -> Material.TNT_MINECART;
            case "COMMAND_BLOCK_MINECART", "MINECART_COMMAND" -> Material.COMMAND_BLOCK_MINECART;
            default -> Material.MINECART;
        };
    }

    private static ItemStack returnedItem(Minecart cart) {
        return namedCart(cartMaterial(cart), cart.getCustomName());
    }

    private static ItemStack namedCart(Material material, String name) {
        ItemStack item = new ItemStack(material);
        if (name != null) {
            var meta = item.getItemMeta();
            meta.setDisplayName(name);
            item.setItemMeta(meta);
        }
        return item;
    }

    private boolean ownedBy(Minecart cart, Player player) {
        return player.getUniqueId().toString().equals(cart.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING));
    }

    private boolean scheduledTrain(Minecart cart) {
        if (scheduled(cart)) return true;
        if (trains == null || !trains.coupled(cart.getUniqueId())) return false;
        return trainCars(cart).stream().anyMatch(this::scheduled);
    }

    private boolean scheduled(Minecart cart) {
        return (lines != null ? lines.bound(cart) : TrainLines.assigned(cart)) || TrainLines.suspended(cart);
    }

    boolean lineAssignable(Minecart cart, Player player) {
        return !trains.trailing(cart.getUniqueId()) && (ownedBy(cart, player) || player.hasPermission("vystormrails.admin"));
    }
    void lineHold(Minecart cart, long until, BlockFace direction, double speed) {
        holds.put(cart.getUniqueId(), new Hold(until, direction, speed, cart.getPersistentDataContainer().get(TrainLines.STATION, PersistentDataType.STRING)));
    }
    void cancelLineHold(Minecart cart) { holds.remove(cart.getUniqueId()); cart.getPersistentDataContainer().remove(WAIT); }
    void cartDestination(Minecart cart, String destination) {
        cart.getPersistentDataContainer().remove(PLATFORM_WORLD);
        cart.getPersistentDataContainer().remove(PLATFORM);
        if (destination == null) cart.getPersistentDataContainer().remove(destKey);
        else cart.getPersistentDataContainer().set(destKey, PersistentDataType.STRING, destination);
    }

    private static boolean survival(Player player) { return player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.ADVENTURE; }

    /** The cart's destination, else that of a rider; in a train the first one found along the train. */
    String destination(Minecart cart) {
        if (destinationsOff) return null;   // destinations.enabled false (1.21.0): carts ride without a destination
        if (trains != null && trains.coupled(cart.getUniqueId())) {
            for (Minecart member : trainCars(cart)) if (scheduled(member))
                return member.getPersistentDataContainer().get(destKey, PersistentDataType.STRING);
        }
        String dest = ownDestination(cart);
        if (dest == null && trains.coupled(cart.getUniqueId()))
            for (UUID id : trains.train(cart.getUniqueId()))
                if (!id.equals(cart.getUniqueId()) && getServer().getEntity(id) instanceof Minecart other && RegionWork.mine(other) && (dest = ownDestination(other)) != null) break;
        return dest;
    }

    /** True when a station with this name is the destination (names ignore case and surrounding spaces). */
    static boolean arrived(String station, String destination) {
        return station != null && destination != null && !station.isBlank() && station.strip().equalsIgnoreCase(destination.strip());
    }

    private List<Minecart> trainCars(Minecart cart) {
        if (trains == null || !trains.coupled(cart.getUniqueId())) return List.of(cart);
        List<Minecart> cars = new ArrayList<>();
        for (UUID id : trains.train(cart.getUniqueId())) {
            if (id.equals(cart.getUniqueId())) cars.add(cart);
            else if (getServer().getEntity(id) instanceof Minecart member && RegionWork.mine(member)) cars.add(member);
        }
        return cars;
    }

    private List<Entity> trainPassengers(Minecart cart) {
        return trainCars(cart).stream().flatMap(member -> member.getPassengers().stream()).toList();
    }

    private Long selectedPlatform(Minecart cart, String name) {
        for (Minecart member : trainCars(cart)) {
            var data = member.getPersistentDataContainer();
            if (data == null || !arrived(name, data.get(destKey, PersistentDataType.STRING)) || !platformWorldMatches(member)) continue;
            return data.get(PLATFORM, PersistentDataType.LONG);
        }
        return null;
    }

    private static boolean matchesPlatform(PersistentDataContainer data, NamespacedKey key, long platform) {
        Long target = data == null ? null : data.get(key, PersistentDataType.LONG);
        return target == null || target == platform;
    }

    private void clearDestination(Minecart cart, String station, long platform) {
        for (Minecart member : trainCars(cart)) {
            var data = member.getPersistentDataContainer();
            if (platformWorldMatches(member) && arrived(station, data.get(destKey, PersistentDataType.STRING)) && matchesPlatform(data, PLATFORM, platform)) cartDestination(member, null);
            for (Entity rider : member.getPassengers())
                if (rider instanceof Player player && arrived(station, destination(player)) && matchesPlatform(player.getPersistentDataContainer(), platformKey(player), platform)) {
                    player.getPersistentDataContainer().remove(personalKey(player));
                    player.getPersistentDataContainer().remove(platformKey(player));
                }
        }
    }

    private String ownDestination(Minecart cart) {
        String dest = platformWorldMatches(cart) ? cart.getPersistentDataContainer().get(destKey, PersistentDataType.STRING) : null;
        if (dest == null)
            for (Entity rider : cart.getPassengers())
                if (rider instanceof Player player) dest = destination(player);
        return dest;
    }

    // ---- command --------------------------------------------------------------------------------------------------

    /**
     * {@code /rails} as a Vystorm Core command tree: names, aliases, usage and help come from {@code commands.rails.*}
     * in the language files (e.g. {@code /schienen ziel}, {@code /铁轨 目的地}); English always works.
     */
    /**
     * Lists a subcommand in tab completion and help only while its switch is on (1.21.0). Core asks at every
     * completion and reads the current config, so a change applies at once; the command still answers the off
     * message. Without a plugin (tests) the node is unchanged.
     */
    private static CommandSpec.Builder hide(RailsPlugin p, CommandSpec.Builder sub, String key) {
        return p == null ? sub : sub.visibleWhen(() -> RailSwitches.on(p.getConfig(), key));
    }

    /** The switches that decide what {@code /rails} lists in tab completion and help. */
    static final List<String> LISTED = List.of(RailSwitches.DESTINATIONS, RailSwitches.MAP, RailSwitches.LINES,
            RailSwitches.STATIONS, RailSwitches.FAVORITES, "fares.enabled", RailSwitches.INFO, "trains.enabled");

    static List<Boolean> listing(org.bukkit.configuration.ConfigurationSection config) {
        return LISTED.stream().map(key -> RailSwitches.on(config, key)).toList();
    }

    /** After a reload: sends players their command list again when a listed switch changed (Core 0.65.0). */
    void refreshIfChanged(List<Boolean> before) {
        if (core != null && !before.equals(listing(getConfig()))) core.command().refresh();
    }

    static List<String> fareSuggestions(List<String> names, String[] raw) {
        String entered = String.join(" ", java.util.Arrays.copyOfRange(raw, 1, raw.length - 1));
        String start = entered.isEmpty() ? "" : entered + " ";
        List<String> options = new ArrayList<>();
        for (String name : names) {
            if (name.regionMatches(true, 0, start, 0, start.length())) options.add(name.substring(start.length()));
            if (name.equalsIgnoreCase(entered)) options.addAll(List.of("off", "5", "10"));
        }
        return options;
    }

    static CommandSpec commandSpec(RailsPlugin p) {
        return CommandSpec.command("rails")
                .permission("vystormrails.use")
                .aliases("vrails", "cart")
                .executes(ctx -> { if (ctx.sender() instanceof Player player) p.openNetwork(player); else ctx.sender().sendMessage("/rails help"); })
                .sub("dest", s -> hide(p, s, RailSwitches.DESTINATIONS).aliases("destination").playerOnly()
                        .arg(Arg.greedy("name").optional().suggests((ctx, prefix) -> {
                            List<String> options = new ArrayList<>(List.of(ctx.valueName("clear")));
                            for (Network.Station station : p.network(ctx.player().getWorld()).stations())
                                if (!station.name().isBlank() && !options.contains(station.name())) options.add(station.name());
                            return options;
                        }))
                        .executes(ctx -> p.destination(ctx.player(), ctx.get("name"), ctx.keyword(ctx.get("name"), "clear") != null)))
                .sub("map", s -> hide(p, s, RailSwitches.MAP).playerOnly().executes(ctx -> p.openNetwork(ctx.player())))
                .sub("line", s -> hide(p, s, RailSwitches.LINES).playerOnly().arg(Arg.greedy("action").optional().suggests((ctx, prefix) -> {
                    String[] raw = ctx.rawArgs();
                    if (raw.length >= 3 && raw[1].equalsIgnoreCase("create")) return LineEditor.suggest(raw, p.stationNames(ctx.player()));
                    return TrainLines.suggest(raw.length - 2, raw.length > 2 ? raw[1] : null, p.lines == null ? List.of() : p.lines.lineIds(ctx.player().getWorld()));
                })).executes(ctx -> {
                    if (p.off(ctx.player(), RailSwitches.LINES)) return;
                    if (p.lines == null) ctx.reply("line-save-failed"); else p.lines.command(ctx.player(), ctx.get("action"));
                }))
                .sub("departures", s -> hide(p, s, RailSwitches.LINES).playerOnly().arg(Arg.greedy("station").optional().suggests((ctx, prefix) ->
                        p.network(ctx.player().getWorld()).stations().stream().map(Network.Station::name)
                                .filter(name -> !name.isBlank()).distinct().toList())).executes(ctx -> {
                    if (p.off(ctx.player(), RailSwitches.LINES)) return;
                    if (p.lines == null) ctx.reply("line-save-failed"); else p.lines.departures(ctx.player(), ctx.get("station"));
                }))
                .sub("stations", s -> hide(p, s, RailSwitches.STATIONS).playerOnly().arg(Arg.greedy("search").optional().suggests((ctx, prefix) -> p.stationNames(ctx.player())))
                        .executes(ctx -> p.stations(ctx.player(), ctx.get("search"))))
                .sub("favorite", s -> hide(p, s, RailSwitches.FAVORITES).playerOnly().arg(Arg.greedy("name").suggests((ctx, prefix) ->
                        p.network(ctx.player().getWorld()).stations().stream().map(Network.Station::name)
                                .filter(name -> !name.isBlank()).distinct().toList()))
                        .executes(ctx -> p.favorite(ctx.player(), ctx.get("name"))))
                .sub("favorites", s -> hide(p, s, RailSwitches.FAVORITES).playerOnly().executes(ctx -> p.openFavorites(ctx.player())))
                .sub("ticket", s -> hide(p, s, "fares.enabled").permission("vystormrails.ticket").playerOnly().executes(ctx -> p.ticket(ctx.player(), false))
                        .sub("buy", b -> b.executes(ctx -> p.confirmTicket(ctx.player(), () -> {}))))
                .sub("fare", s -> s.permission("vystormrails.fare").arg(Arg.greedy("station").optional().suggests((ctx, prefix) ->
                                fareSuggestions(p.fareStations(ctx.sender()), ctx.rawArgs())))
                        .executes(ctx -> p.fareCommand(ctx.sender(), ctx.get("station"))))
                .sub("info", s -> hide(p, s, RailSwitches.INFO).playerOnly()
                        .arg(Arg.greedy("option").optional().suggests((ctx, prefix) -> List.of("quiet", "speedometer", "park", "claim")))
                        .executes(ctx -> p.preference(ctx.player(), ctx.get("option"))))
                .sub("blocks", s -> hide(p, s, RailSwitches.INFO).executes(ctx -> p.blocks(ctx.sender())))
                .sub("uncouple", s -> hide(p, s, "trains.enabled").permission("vystormrails.train").playerOnly().executes(ctx -> {
                    if (p.off(ctx.player(), "trains.enabled")) return;
                    Minecart cart = p.cartOf(ctx.player());
                    if (cart == null) throw ctx.fail("no-cart");
                    if (!p.trains.maySplit(ctx.player(), cart)) return;
                    ctx.reply(p.trains.uncouple(cart) ? "train-uncoupled" : "train-not-coupled");
                }))
                .sub("reload", s -> s.permission("vystormrails.admin").executes(ctx -> {
                    String problem = p.load();
                    if (problem != null) ctx.reply("config-error", "problem", problem);
                    else ctx.reply("reloaded", "blocks", Integer.toString(p.blockSpeeds.size()));
                }))
                .build();
    }

    Network.Station favoriteStation(Player player, String name) {
        Network network = network(player.getWorld());
        Location at = player.getLocation();
        for (Network.Station station : network.search(name, at.getBlockX(), at.getBlockZ())) {
            if (!station.name().equalsIgnoreCase(name.strip())) continue;
            if (stationStillThere(player.getWorld(), station) && network.stations().contains(station)) return station;
        }
        return null;
    }

    void favorite(Player player, String name) {
        if (off(player, RailSwitches.FAVORITES)) return;
        Network.Station station = favoriteStation(player, name);
        if (station == null) { lang.send(player, "favorites-missing"); return; }
        UUID world = player.getWorld().getUID();
        List<String> names = Favorites.read(player, world);
        Favorites.Result result = Favorites.add(names, station.name(), favoritesLimit);
        if (result == Favorites.Result.ADDED) Favorites.save(player, world, names);
        lang.send(player, switch (result) {
            case ADDED -> "favorites-added";
            case EXISTS -> "favorites-exists";
            case FULL -> "favorites-full";
        }, "station", station.name(), "limit", Integer.toString(favoritesLimit));
    }

    void stations(Player player, String query) {
        if (off(player, RailSwitches.STATIONS)) return;
        Location location = player.getLocation();
        List<Network.Station> found = network(player.getWorld()).search(query, location.getBlockX(), location.getBlockZ());
        if (found.isEmpty()) { lang.send(player, "stations-empty"); return; }
        lang.send(player, "stations-header", "shown", Integer.toString(Math.min(10, found.size())), "total", Integer.toString(found.size()));
        for (Network.Station station : found.subList(0, Math.min(10, found.size())))
            lang.send(player, "stations-entry", "station", station.name(),
                    "distance", Integer.toString(Network.distance(station, location.getBlockX(), location.getBlockZ())),
                    "x", Integer.toString(station.x()), "y", Integer.toString(station.y()), "z", Integer.toString(station.z()));
        lang.send(player, "stations-hint");
    }

    private void destination(Player player, String input, boolean clear) {
        if (off(player, RailSwitches.DESTINATIONS)) return;
        if (input == null) {
            String dest = destination(player);
            lang.send(player, dest == null ? "dest-none" : "dest-show", "dest", dest == null ? "" : dest);
            return;
        }
        if (clear || input.strip().equals("-")) { setDestination(player, null); return; }
        String dest = input.strip();
        List<String> names = stationNames(player);
        if (dest.startsWith("=") && dest.length() > 1) { setDestination(player, dest.substring(1).strip()); return; }
        if (names.isEmpty() || names.stream().anyMatch(dest::equalsIgnoreCase)) { setDestination(player, dest); return; }
        List<String> similar = names.stream().filter(name -> difference(name, dest) <= Math.max(2, Math.min(4, dest.length() / 4)))
                .sorted(java.util.Comparator.comparingInt(name -> difference(name, dest))).limit(3).toList();
        if (similar.isEmpty() || signCache.values().stream().flatMap(Optional::stream)
                .anyMatch(sign -> sign.routes().containsKey(dest.toLowerCase(Locale.ROOT)))) {
            lang.send(player, "rail-custom-label");
            setDestination(player, dest);
        } else lang.send(player, "rail-custom-choice", "dest", dest, "stations", String.join(", ", similar));
    }

    static int difference(String a, String b) {
        a = a.toLowerCase(Locale.ROOT); b = b.toLowerCase(Locale.ROOT);
        int[] row = new int[b.length() + 1];
        for (int j = 0; j < row.length; j++) row[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j < row.length; j++) {
                int previous = row[j];
                row[j] = Math.min(Math.min(row[j-1], previous) + 1, diagonal + (a.charAt(i-1) == b.charAt(j-1) ? 0 : 1));
                diagonal = previous;
            }
        }
        return row[b.length()];
    }

    Minecart cartOf(Player player) {
        return player.getVehicle() instanceof Minecart riding ? riding
                : core.compat().gameplay().getTargetEntity(player, 6) instanceof Minecart looked ? looked : null;
    }

    private void info(Player player) {
        if (off(player, RailSwitches.INFO)) return;
        Minecart cart = cartOf(player);
        if (cart == null) { lang.send(player, "no-cart"); return; }
        String owner = cart.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        String ownerName = "-";
        try { if (owner != null) ownerName = Optional.ofNullable(getServer().getOfflinePlayer(UUID.fromString(owner)).getName()).orElse("?"); } catch (IllegalArgumentException ignored) { }
        Double own = cart.getPersistentDataContainer().get(speedKey, PersistentDataType.DOUBLE);
        lang.send(player, "info", "kmh", Integer.toString(Track.kmh(cart.getVelocity().length())), "max", Integer.toString(Track.kmh(cart.getMaxSpeed())),
                "speed", own == null ? "-" : Track.kmh(own) + " km/h", "dest", Optional.ofNullable(destination(cart)).orElse("-"), "owner", ownerName);
        if (trains.coupled(cart.getUniqueId())) lang.send(player, "info-train", "cars", Integer.toString(trains.length(cart.getUniqueId())));
    }

    private void sendBlocks(CommandSender sender, String key, List<Material> materials, String speed) {
        var platform = core.compat().platform();
        Component names = Component.join(net.kyori.adventure.text.JoinConfiguration.separator(Component.text(", ")),
                materials.stream().map(m -> Component.translatable(platform.translationKey(m))).toList());
        Component text = lang.component(sender, key, "block", "{material}", "kmh", speed)
                .replaceText(builder -> builder.matchLiteral("{material}").replacement(names));
        platform.sendMessage(sender, text);
    }

    private void blocks(CommandSender sender) {
        if (off(sender, RailSwitches.INFO)) return;
        lang.send(sender, "blocks-header");
        var speeds = getConfig().getConfigurationSection("speed.blocks");
        if (speeds != null && (!(sender instanceof Player) || RailSwitches.on(getConfig(), RailSwitches.SPEED_BLOCKS)))
            for (String key : speeds.getKeys(false)) {
                double speed = speeds.getDouble(key);
                if (!Double.isFinite(speed) || speed <= 0) continue;
                speed = Math.min(speed, cap);
                if (sender instanceof Player) {
                    String normalized = key.toUpperCase(Locale.ROOT);
                    List<Material> materials = blockSpeeds.keySet().stream().filter(m -> normalized.startsWith("*")
                            ? m.name().endsWith(normalized.substring(1)) : m.name().equals(normalized)).sorted().toList();
                    if (!materials.isEmpty()) sendBlocks(sender, "blocks-speed", materials, Integer.toString(Track.kmh(speed)));
                } else lang.send(sender, "blocks-speed", "block", CartBlocks.name(key), "kmh", Integer.toString(Track.kmh(speed)));
            }
        for (String[] line : cartBlocks.describe()) {
            String key = line[0];
            if (sender instanceof Player) {
                if (key.equals("blocks-slide") && !cartBlocks.steeringAvailable()) key = "blocks-slide-passive";
                if (key.equals("blocks-spin") && !cartBlocks.reverses()) key = "blocks-spin-forward";
            }
            if (sender instanceof Player) {
                List<Material> materials = java.util.Arrays.stream(line[1].split(", ")).map(name -> Material.matchMaterial(name.toUpperCase(Locale.ROOT).replace(' ', '_')))
                        .filter(java.util.Objects::nonNull).toList();
                sendBlocks(sender, key, materials, "");
            } else lang.send(sender, key, "block", line[1]);
        }
    }
}
