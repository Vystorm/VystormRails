package at.esoren.vystormrails;

import at.esoren.vystormrails.blocks.CartBlocks;
import at.esoren.vystormrails.blocks.CartRemovals;
import at.esoren.vystormrails.command.RailsCommand;
import at.esoren.vystormrails.fares.Fares;
import at.esoren.vystormrails.lines.LineChunks;
import at.esoren.vystormrails.lines.LineEditor;
import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.menu.FavoritesMenu;
import at.esoren.vystormrails.menu.NetworkMenu;
import at.esoren.vystormrails.menu.RailsMenuEntries;
import at.esoren.vystormrails.menu.RailsPanel;
import at.esoren.vystormrails.menu.RailsPanels;
import at.esoren.vystormrails.menu.StationMenu;
import at.esoren.vystormrails.menu.StationPicker;
import at.esoren.vystormrails.network.Favorites;
import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.network.RailSurvey;
import at.esoren.vystormrails.signs.RailSign;
import at.esoren.vystormrails.stats.RailsPlaceholders;
import at.esoren.vystormrails.stats.RideCounts;
import at.esoren.vystormrails.track.RouteCache;
import at.esoren.vystormrails.track.TrackLookup;
import at.esoren.vystormrails.trains.Trains;
import static at.esoren.vystormrails.RailsFlags.Key.*;

import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages;
import Vystorm.vystorm_core.lang.Lang;
import Vystorm.vystorm_core.schedule.TaskGroup;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Rail;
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
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Vystorm Rails: faster minecarts with speed blocks and signs, braking before curves and slopes, stations, destinations
 * and switches, carts that go back into the inventory, mobs pushed off the track. Work happens only when a cart enters a
 * new block; sign lookups are cached per block.
 * <p>This class owns the state, the start and stop, and the Bukkit handlers; the feature code it calls lives in
 * {@link CartRouting}, {@link RailSigns}, {@link StationHolds}, {@link Destinations}, {@link FareDesk},
 * {@link CartReturns}, {@link Speedometer}, {@link RailsCommand} and {@link RailsConfig}. Server thread (Folia: see
 * each method) only.
 * Internal, not API.
 */
public final class RailsPlugin implements Listener {
    /** Internal, not API. */
    public final JavaPlugin owner;

    RailsPlugin(JavaPlugin owner) { this.owner = owner; }

    /** Internal, not API. */
    public org.bukkit.Server getServer() { return owner.getServer(); }
    /** Internal, not API. */
    public java.io.File getDataFolder() { return owner.getDataFolder(); }
    /** Internal, not API. */
    public java.util.logging.Logger getLogger() { return owner.getLogger(); }
    /** Internal, not API. */
    public org.bukkit.configuration.file.FileConfiguration getConfig() { return owner.getConfig(); }
    /** Internal, not API. */
    public boolean isEnabled() { return owner.isEnabled(); }

    /** {@code station}: the fare station the cart leaves when the hold ends (null for freight stops). */
    record Hold(long until, BlockFace direction, double speed, String station) {
        Hold(long until, BlockFace direction, double speed) { this(until, direction, speed, null); }
    }

    record SignKey(UUID world, long position) {
        static SignKey of(Vystorm.vystorm_core.compat.PlatformCompatInterface platform, Block block) {
            return new SignKey(block.getWorld().getUID(), platform.getBlockKey(block));
        }
    }

    /** Internal, not API. */
    public final Map<SignKey, Optional<RailSign>> signCache = new java.util.concurrent.ConcurrentHashMap<>();
    static final NamespacedKey PLATFORM = new NamespacedKey("vystormrails", "platform");
    static final NamespacedKey PLATFORM_WORLD = new NamespacedKey("vystormrails", "platform_world");

    /** Internal, not API. */
    public void pin(Player player, Network.Station stop) { new Destinations(this).pin(player, stop); }

    static final NamespacedKey WAIT = new NamespacedKey("vystormrails", "station_wait");
    /** Internal, not API. */
    public static final NamespacedKey PARK = new NamespacedKey("vystormrails", "park_on_exit");
    /** Internal, not API. */
    public static final NamespacedKey QUIET = new NamespacedKey("vystormrails", "quiet");
    /** Internal, not API. */
    public static final NamespacedKey HIDE_SPEED = new NamespacedKey("vystormrails", "hide_speed");
    final Map<UUID, Long> noticeUntil = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, Hold> holds = new java.util.concurrent.ConcurrentHashMap<>();
    /** Rebuilt as a whole by load() (1.27.0): carts on other region threads never see a half-filled map. Internal, not API. */
    public volatile Map<Material, Double> blockSpeeds = new EnumMap<>(Material.class);
    final Map<UUID, Network> networks = new java.util.concurrent.ConcurrentHashMap<>();
    /** Worlds whose network file was unreadable: moved aside and not saved until the next restart. */
    final java.util.Set<UUID> brokenNetworks = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The Core hub; set first thing in onEnable. Internal, not API. */
    public Vystorm.vystorm_core.API core;
    /** Created in onEnable: the cart blocks need Core's compatibility parts. Internal, not API. */
    public CartBlocks cartBlocks;
    /** Auto-routing results per junction, heading and destination; valid for one revision of the world's network. */
    final RouteCache routes = new RouteCache(10_000);
    /** Internal, not API. */
    public Trains trains;
    boolean routing = true;
    int routingLimit = 4000;
    /** Internal, not API. */
    public int favoritesLimit = 18;
    /** Internal, not API. */
    public Lang lang;
    RailsPanels panels;
    TaskGroup tasks;
    /** Hands cart and chunk work to the thread that owns it (Folia); at once on Paper, Purpur and Spigot. */
    RegionWork work;
    /** The rail each held cart stood on at its last hold tick: the free-platform check of carts in other regions. */
    final Map<UUID, Long> heldAt = new java.util.concurrent.ConcurrentHashMap<>();
    /** Internal, not API. */
    public NamespacedKey speedKey, destKey, ownerKey;
    /** Internal, not API. */
    public TrainLines lines;
    Fares fares;
    String header = "[rails]";
    /** Internal, not API. */
    public double defaultSpeed = 0.4, cap = 1.5, curveSpeed = 0.4, mobDamage = 4, pushSpeed = 0.25;
    int lookahead = 3;
    RailsFlags flags = RailsFlags.NONE;
    boolean slowBeforeCurves = true, pushMobs = true, passPlayers = true, emptyPickup = false;
    boolean returnOnExit = true, returnOnBreak = true, speedometer = true, arrivalTitle = true, arrivalClear = true;
    /**
     * signs.enabled, destinations.enabled and lines.enabled, read in load() because they are asked on every cart move.
     * Kept as "off" flags so a plugin object without load() (tests) behaves as before: everything on.
     */
    boolean signsOff, destinationsOff, linesOff;
    /** 1.27.0: wait while the next platform is taken ({@code stations.wait-for-free-platform}), announce the next stop of a line. */
    boolean waitForPlatform = true, announceNextStop = true;
    long platformWaitMillis = 60_000;
    /** When the console was last told that fares.payee is unknown (0 = never); FareDesk warns at most once an hour. */
    volatile long unknownPayeeWarned;
    /** Carts whose stop is over but whose next platform is taken: cart -> {packed target platform, wait start}. */
    final Map<UUID, long[]> platformWaits = new java.util.concurrent.ConcurrentHashMap<>();
    /** 1.27.0: when each riding player got into his cart, for the trip_time placeholder. */
    final Map<UUID, Long> rideStarts = new java.util.concurrent.ConcurrentHashMap<>();
    /** 1.27.0: chunk tickets for carts on scheduled lines ({@code lines.keep-chunks-loaded}). */
    LineChunks lineChunks;
    boolean keepLineChunks = true;
    int maxKeptCarts = 16;

    /** The Core hub for the classes of this plugin (they get the plugin in their constructor). Internal, not API. */
    public Vystorm.vystorm_core.API core() { return core; }

    /** Cart and chunk work on the owning thread (1.27.0); everything at once before onEnable (tests). Internal, not API. */
    public RegionWork work() { return work == null ? RegionWork.INLINE : work; }

    /** This plugin's task group (1.27.0), created first thing in onEnable. Internal, not API. */
    public TaskGroup tasks() { return tasks; }

    /** Work for a player on his next tick, on his thread (Folia); skipped when he left by then. Internal, not API. */
    public void nextTick(Player player, Runnable action) { tasks.entity(player, action); }

    /** A command as the player, on his thread (Folia); at once on Paper, Purpur and Spigot. Internal, not API. */
    public void playerCommand(Player player, String line) {
        if (tasks == null) player.performCommand(line); else tasks.command(player, line);
    }

    void onEnable() {
        core = CoreApi.api().orElseThrow();
        tasks = core.tasks().of(owner, "rails");
        work = new RegionWork(core.tasks(), tasks);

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
        new RailsConfig(this).openFares();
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
        getServer().getPluginManager().registerEvents(new NetworkMenu.Clicks(this, core.compat().inventory()), owner);
        getServer().getPluginManager().registerEvents(new StationPicker.Clicks(core.compat().inventory()), owner);
        getServer().getPluginManager().registerEvents(new StationMenu.Clicks(this, core.compat().inventory()), owner);
        if (!registerPanels()) try {
            core.gui().registerMenu(owner, "network", lang.ref("menu-rails"), org.bukkit.Material.MINECART,
                    p -> RailSwitches.on(getConfig(), RailSwitches.MAP) && p.hasPermission("vystormrails.use"), this::openNetwork,
                    Vystorm.vystorm_core._uiMethods.menu.MenuCategory.WORLD.group(), lang.ref("menu-rails-desc"));
        } catch (RuntimeException noMainMenu) { getLogger().fine("Vystorm Core main menu not available: " + noMainMenu); }
        getServer().getPluginManager().registerEvents(new FavoritesMenu.Clicks(core.compat().inventory()), owner);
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
        tasks.timer(1L, 1L, new StationHolds(this)::tickHolds);
        tasks.timer(1L, 1L, () -> cartBlocks.tick(getServer().getOnlinePlayers()));
        tasks.timer(1L, 1L, trains::tick);
        tasks.timer(1200L, 1200L, routes::clear);
        tasks.timer(100L, 100L, () -> { if (!signsOff && activeLines() != null) lines.retryServices(); });
        tasks.timer(10L, 10L, new Speedometer(this)::tickSpeedometer);
        tasks.timer(6000L, 6000L, () -> saveNetworks(true));
        if (lines != null) lines.start();
        lineChunks = new LineChunks(owner, getDataFolder().toPath().resolve("kept-chunks.yml"), core.data().files(), getLogger());
        if (lines != null && getConfig().getBoolean("lines.keep-chunks-loaded", true) && RailSwitches.on(getConfig(), RailSwitches.LINES))
            lineChunks.restore(System.currentTimeMillis());
        tasks.timer(20L, 20L, new StationHolds(this)::tickLineChunks);
        for (World world : getServer().getWorlds())
            for (Minecart cart : world.getEntitiesByClass(Minecart.class))
                work.cart(cart, new RegionWork.Key("wait", cart.getUniqueId()), () -> new StationHolds(this).restoreWait(cart), null);
        core.settings().config().register(owner, "config.yml", this::load);
        new RailsConfig(this).describeSwitches();
        try {
            RailsPlaceholders.register(core.placeholders(), owner, lang, placeholderSource());
        } catch (RuntimeException unavailable) { getLogger().warning("Placeholders not registered: " + unavailable); }
        rankingsReady = true;
        applyRankings();
        tasks.timer(1200L, 1200L, this::saveRides);
        core.command().register(owner, lang, RailsCommand.commandSpec(this));
        RailsMenuEntries.register(this);
    }

    /**
     * Whether an open inventory is one of this plugin's chest menus (network, favorites, station, station picker or
     * any later one): its holder is a class of this plugin. Internal, not API.
     */
    public static boolean ownMenu(Object holder) {
        return holder != null && holder.getClass().getName().startsWith("at.esoren.vystormrails.");
    }

    void onDisable() {
        if (panels != null) {
            try { panels.close(); }
            catch (RuntimeException failure) { getLogger().fine("Rail panels could not close: " + failure); }
            panels = null;
        }
        if (tasks != null) tasks.close();
        // core is null only when onEnable failed before the menus were registered: no rails menu can be open then
        var inventory = core == null ? null : core.compat().inventory();
        if (inventory != null) for (Player player : getServer().getOnlinePlayers()) {
            if (!work().mine(player)) continue; // Folia: players are kicked before plugins stop
            var holder = inventory.top(player.getOpenInventory()).getHolder();
            if (ownMenu(holder)) player.closeInventory();   // the icons of a menu left open could be taken out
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

    /** Internal, not API. */
    public void openNetwork(Player player) { openMenu(player, false); }
    /** Internal, not API. */
    public void openStations(Player player) {
        if (panels != null) panels.stations(player); else openNetwork(player);
    }

    /** Internal, not API. */
    public void openFavorites(Player player) { openMenu(player, true); }

    /** Answers with the shared off message when a feature is switched off (1.21.0); true when it is off. Internal, not API. */
    public boolean off(CommandSender sender, String key) {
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

    /** Internal, not API. */
    public long lateGraceMillis() { return Math.clamp(getConfig().getLong("lines.late-grace-seconds", 0), 0, 60) * 1000; }

    /** Internal, not API. */
    public TrainLines activeLines() { return linesOff ? null : lines; }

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

    /** True once config.yml was applied; a later broken file then keeps these settings. */
    boolean configLoaded;
    boolean tutorialRegistered;

    java.util.Set<String> acceptedHeaders = java.util.Set.of();
    final java.util.Set<SignKey> oldSigns = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Reads config.yml (start and reload); returns the problem or null. See {@link RailsConfig#load()}. Internal, not API. */
    public String load() { return new RailsConfig(this).load(); }

    // ---- rankings rails:distance and rails:trips (1.22.0) -----------------------------------------------------------

    RideCounts rides;
    /** rankings.enabled, read in load() because it is asked on every cart move; an "off" flag like the others. */
    boolean rankingsOff;
    /** True once onEnable registered the placeholders; the first load() declares nothing yet. */
    boolean rankingsReady;

    /**
     * Declares the rankings on a Core with the capability {@code placeholder-rankings} (0.67.0); on an older Core
     * nothing happens. At start and after every reload, so {@code rankings.enabled} applies without a restart.
     */
    void applyRankings() {
        if (!rankingsReady || core == null) return;
        boolean has;
        try { has = CoreApi.has("placeholder-rankings"); } catch (RuntimeException | LinkageError old) { has = false; }
        RailsPlaceholders.rankings(core.placeholders(), owner, has, !rankingsOff, rides, lang, getLogger());
    }

    /**
     * Blocks ridden by every player in a moving minecart (VehicleMoveEvent: one step per tick). The distance counts
     * only while the cart has a destination or runs on a line (an AFK loop fills no ranking); rides always count.
     */
    void countRide(Minecart cart, Location from, Location to) {
        if (rankingsOff || rides == null || !(cart instanceof RideableMinecart) || from.getWorld() != to.getWorld()) return;
        List<Entity> passengers = cart.getPassengers();
        if (passengers.isEmpty()) return;
        double dx = to.getX() - from.getX(), dy = to.getY() - from.getY(), dz = to.getZ() - from.getZ();
        double blocks = Math.sqrt(dx * dx + dy * dy + dz * dz);
        Destinations destinations = new Destinations(this);
        String destination = destinations.destination(cart);
        boolean routed = (destination != null && !destination.isBlank()) || destinations.scheduledTrain(cart);
        for (Entity rider : passengers) if (rider instanceof Player player) rides.moved(player.getUniqueId(), player.getName(), blocks, routed);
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
    public void onMove(VehicleMoveEvent event) { new CartRouting(this).move(event); }

    /** Top speed here: the block below the rail, else the cart's own speed (signs), else the default; braked before curves. */
    double maxSpeed(Minecart cart, Block rail, BlockFace heading) {
        Block support = rail.getRelative(BlockFace.DOWN);
        Double block = blockSpeeds.get(support.getType());
        if (block != null && !flags.allowed(RAIL_SPEED, support.getLocation())) block = null;
        double speed = block != null ? block : cart.getPersistentDataContainer().getOrDefault(speedKey, PersistentDataType.DOUBLE, defaultSpeed);
        speed = Math.min(speed, cap);
        if (slowBeforeCurves && speed > curveSpeed && heading != null && flags.allowed(RAIL_SPEED, rail.getLocation()) && TrackLookup.bendAhead(work(), rail, heading, lookahead, blockAtEnd -> cartBlocks.launches(blockAtEnd))) speed = curveSpeed;
        return speed;
    }

    long freightMoved;

    boolean freightEnabled() { return getConfig().getBoolean("freight.enabled", true); }

    // ---- tickets and fares ----------------------------------------------------------------------------------------

    boolean faresEnabled() { return fares != null && getConfig().getBoolean("fares.enabled", true); }

    boolean economyReady() { return core != null && economy() != null; }

    Vystorm.vystorm_core._integrations.vault.VaultInterface economy() {
        try { var vault = core.vault(); return vault != null && vault.isEconomyAvailable() ? vault : null; }
        catch (RuntimeException | LinkageError none) { return null; }
    }

    /** Riders of a cart leaving a fare station pay (or show a day ticket); who cannot pay stays at the station. */
    static UUID worldId(Entity entity) {
        return entity.getWorld() == null ? null : entity.getWorld().getUID();
    }

    String waitText(Player player, long seconds) {
        long minutes = Math.ceilDiv(seconds, 60L);
        if (minutes < 60) return lang.plain(player, "rail-minutes", "minutes", minutes);
        return lang.plain(player, "rail-hours-minutes", "hours", minutes / 60, "minutes", minutes % 60);
    }

    /** Internal, not API. */
    public RailsPanel.Board board(Player player, String station) { return new FareDesk(this).board(player, station); }

    /** Internal, not API. */
    public void confirmTicket(Player player, Runnable back) { new FareDesk(this).confirmTicket(player, back); }

    /** Internal, not API. */
    public void ticket(Player player, boolean buy) { new FareDesk(this).ticket(player, buy); }

    /** {@code /rails fare [station] [amount|off]}: lists fares or sets one (admins). Internal, not API. */
    public List<String> stationNames(Player player) {
        return network(player.getWorld()).stations().stream().map(Network.Station::name).filter(n -> !n.isBlank()).distinct().toList();
    }

    /** Internal, not API. */
    public boolean saved(Player player, String name) {
        return Favorites.read(player, player.getWorld().getUID()).stream().anyMatch(name::equalsIgnoreCase);
    }

    /** Internal, not API. */
    public void lineMenu(Player player) {
        if (activeLines() != null && player.hasPermission("vystormrails.train")) new LineEditor(this, player).open();
    }

    /** Internal, not API. */
    public void editFare(Player player, String station, Runnable back) { new FareDesk(this).editFare(player, station, back); }

    /** Internal, not API. */
    public List<String> fareStations(CommandSender sender) { return new FareDesk(this).fareStations(sender); }

    /** Internal, not API. */
    public void fareCommand(CommandSender sender, String input) { new FareDesk(this).fareCommand(sender, input); }

    void fare(CommandSender sender, String station, String amountText) { new FareDesk(this).fare(sender, station, amountText); }

    public void loadedWaits(org.bukkit.event.world.EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) if (entity instanceof Minecart cart) new StationHolds(this).restoreWait(cart);
    }

    /** The rail a stopped cart stands on: stations centre carts on their rail, a cart is never a block above it. Internal, not API. */
    public static long standingAt(Location at) {
        return Network.pack(at.getBlockX(), (int) Math.floor(at.getY() + 0.01), at.getBlockZ());
    }

    /** Where a line cart's train was at its last report: the ids of its cars and their positions and headings. */
    record LineReport(List<UUID> cars, List<LineChunks.Car> positions) {}
    final Map<UUID, LineReport> lineReports = new java.util.concurrent.ConcurrentHashMap<>();

    // ---- signs ----------------------------------------------------------------------------------------------------

    /** Internal, not API. */
    public int oldHeaderCount() { return oldSigns.size(); }

    /** Internal, not API. */
    public void indexSign(Block block) { new RailSigns(this).indexSign(block); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) { new RailSigns(this).signChange(event); }

    /**
     * Block break and place go through Core's stages, so Core decides when they run among all Vystorm plugins. Both
     * only keep the rail network and the sign cache up to date: OBSERVE, the final outcome, never a cancelled event.
     */
    void handleBlockEvents(EventStages stages) {
        stages.handle(owner, BlockBreakEvent.class, EventStage.OBSERVE, this::onBreak);
        stages.handle(owner, BlockPlaceEvent.class, EventStage.OBSERVE, this::onPlace);
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void onBreak(BlockBreakEvent event) { new RailSigns(this).onBreak(event); }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void onPlace(BlockPlaceEvent event) { new RailSigns(this).onPlace(event); }

    /** The rail a sign belongs to: two blocks above a standing sign, above the block a wall sign hangs on; null otherwise. */
    static Block railForSign(Block sign) {
        if (sign.getBlockData() instanceof org.bukkit.block.data.type.WallSign wall) return sign.getRelative(wall.getFacing().getOppositeFace()).getRelative(BlockFace.UP);
        if (sign.getBlockData() instanceof org.bukkit.block.data.type.Sign) return sign.getRelative(BlockFace.UP, 2);
        return null;
    }

    // ---- network map ----------------------------------------------------------------------------------------------

    /** Internal, not API. */
    public Lang lang() { return lang; }

    /** Internal, not API. */
    public Network network(World world) {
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

    Path networkFile(UUID world) { return getDataFolder().toPath().resolve("network").resolve(world + ".bin"); }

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
     * Internal, not API.
     */
    public boolean stationStillThere(World world, Network.Station station) {
        if (!work().mine(world, station.x() >> 4, station.z() >> 4) || !world.isChunkLoaded(station.x() >> 4, station.z() >> 4)) return true;
        for (RailSign sign : new RailSigns(this).signs(world.getBlockAt(station.x(), station.y(), station.z()), false))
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

    /** Internal, not API. */
    public String destination(Player player) { return new Destinations(this).destination(player); }

    /** The named station closest to the player in their world, or null when there is none. Internal, not API. */
    public Network.Station nearestStation(Player player) {
        World world = player.getWorld();
        Network network = network(world);
        Network.Station station;
        while ((station = network.nearest(player.getLocation().getBlockX(), player.getLocation().getBlockZ())) != null && !stationStillThere(world, station)) { }
        return station;
    }

    /** Sets or (null) clears the player's destination and that of the cart they ride. Internal, not API. */
    public void setDestination(Player player, String dest) { new Destinations(this).setDestination(player, dest); }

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
            for (Minecart member : new Destinations(this).trainCars(cart)) {
                Hold hold = holds.get(member.getUniqueId());
                if (hold != null && hold.station() != null) { new FareDesk(this).previewFare(player, cart, hold.station(), hold.until()); break; }
            }
        }
        if (new Destinations(this).scheduledTrain(cart)) return;
        String dest = destination(player);
        if (dest != null) {
            cartDestination(cart, dest);
            Long platform = player.getPersistentDataContainer().get(Destinations.platformKey(player), PersistentDataType.LONG);
            if (platform != null) Destinations.pinCart(cart, platform);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExit(VehicleExitEvent event) { new CartReturns(this).exit(event); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDestroy(VehicleDestroyEvent event) { new CartReturns(this).destroy(event); }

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

    /** Stage OBSERVE on PlayerJoinEvent, registered in onEnable. */
    public void pendingReturns(org.bukkit.event.player.PlayerJoinEvent event) { new CartReturns(this).pendingReturns(event); }

    /** Internal, not API. */
    public boolean lineAssignable(Minecart cart, Player player) {
        return !trains.trailing(cart.getUniqueId()) && (new CartReturns(this).ownedBy(cart, player) || player.hasPermission("vystormrails.admin"));
    }
    /** Internal, not API. */
    public void lineHold(Minecart cart, long until, BlockFace direction, double speed) {
        holds.put(cart.getUniqueId(), new Hold(until, direction, speed, cart.getPersistentDataContainer().get(TrainLines.STATION, PersistentDataType.STRING)));
    }
    /** Internal, not API. */
    public void cancelLineHold(Minecart cart) { holds.remove(cart.getUniqueId()); cart.getPersistentDataContainer().remove(WAIT); }
    /** Internal, not API. */
    public void cartDestination(Minecart cart, String destination) {
        cart.getPersistentDataContainer().remove(PLATFORM_WORLD);
        cart.getPersistentDataContainer().remove(PLATFORM);
        if (destination == null) cart.getPersistentDataContainer().remove(destKey);
        else cart.getPersistentDataContainer().set(destKey, PersistentDataType.STRING, destination);
    }

    /** The cart's destination, else that of a rider; in a train the first one found along the train. Internal, not API. */
    public String destination(Minecart cart) { return new Destinations(this).destination(cart); }

    // ---- command (RailsCommand) ------------------------------------------------------------------------------------

    void refreshIfChanged(List<Boolean> before) { new RailsCommand(this).refreshIfChanged(before); }

    /** Internal, not API. */
    public Network.Station favoriteStation(Player player, String name) { return new RailsCommand(this).favoriteStation(player, name); }

    /** Internal, not API. */
    public void favorite(Player player, String name) { new RailsCommand(this).favorite(player, name); }

    /** Internal, not API. */
    public void stations(Player player, String query) { new RailsCommand(this).stations(player, query); }

    /** Internal, not API. */
    public Minecart cartOf(Player player) { return new RailsCommand(this).cartOf(player); }

}
