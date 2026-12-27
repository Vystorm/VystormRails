package at.esoren.vystormrails;


import at.esoren.vystormrails.config.ConfigNumbers;
import at.esoren.vystormrails.command.RailsCommand;
import at.esoren.vystormrails.fares.Fares;
import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.stats.RideCounts;
import Vystorm.vystorm_core.lang.Lang;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reading config.yml into {@link RailsPlugin} (start and reload), the sign header history, the switch
 * descriptions and restoring broken data files after a repair. Server thread only.
 */
final class RailsConfig {
    private final RailsPlugin rails;

    RailsConfig(RailsPlugin rails) { this.rails = rails; }

    /** One-line descriptions for /vadmin features and the older booleans declared as switches (1.21.0). */
    void describeSwitches() {
        try { declareSwitches(rails.core.settings().config(), rails.owner, rails.lang); }
        catch (RuntimeException unavailable) { rails.getLogger().fine("Switch descriptions unavailable: " + unavailable); }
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

    /**
     * Start and reload read config.yml through here. A file with a YAML error is never saved over: it is reported and
     * left as it is (jar defaults at start, the last good settings on a reload). Returns the problem or null.
     */
    static String readConfig(Vystorm.vystorm_core.config.YamlFilesInterface yaml, org.bukkit.plugin.java.JavaPlugin plugin, boolean reload) {
        // every good read keeps config.last-good.yml; only the start falls back to it, a reload keeps the settings in use
        boolean keepLastGood = !reload || yaml.problem(new java.io.File(plugin.getDataFolder(), "config.yml")) == null;
        String problem = yaml.safeReload(plugin, keepLastGood);
        if (problem == null && !plugin.getConfig().contains("favorites.max-per-world", true)) {
            plugin.getConfig().set("favorites.max-per-world", 18);
            plugin.saveConfig();
        }
        return problem;
    }

    void updateTutorial() {
        boolean enabled = RailSwitches.on(rails.getConfig(), RailSwitches.TUTORIAL);
        if (rails.tutorialRegistered == enabled) return;
        try {
            if (enabled) rails.core.registerTutorial(rails.owner);
            else rails.core.gui().unregisterMenu(rails.owner, "tutorial");
            rails.tutorialRegistered = enabled;
        } catch (RuntimeException | LinkageError unavailable) { rails.getLogger().fine("Tutorial registration unavailable: " + unavailable); }
    }

    void loadHeaders(String oldHeader) {
        Path file = rails.getDataFolder().toPath().resolve("sign-headers.txt");
        try {
            var known = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            if (Files.isRegularFile(file)) known.addAll(Files.readAllLines(file));
            if (!known.contains(rails.header)) {
                if (Files.exists(file) && oldHeader != null) known.add(oldHeader);
                known.add(rails.header);
                rails.core.data().files().write(file, String.join("\n", known).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            known.remove(rails.header);
            rails.acceptedHeaders = known;
        } catch (IOException failure) { rails.getLogger().warning("Cannot store sign header history: " + failure); }
    }

    void openFares() {
        Path file = rails.getDataFolder().toPath().resolve("fares.yml");
        try { rails.fares = Fares.open(file, rails.core.data().files()); }
        catch (IOException | RuntimeException invalid) {
            if (Files.isRegularFile(file)) copyAside(file, invalid.toString());
            rails.getLogger().severe("Fare sales and edits paused. Repair " + file.getFileName() + " and run /rails reload: " + invalid);
        }
    }

    /**
     * Keeps a copy of a fares.yml that could not be opened, for any reason (Core's copy covers YAML errors only), as
     * {@code <name>.broken-<time>-<id>} next to it before a later save may replace it.
     */
    private void copyAside(Path file, String problem) {
        Path copy = file.resolveSibling(file.getFileName() + ".broken-" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))
                + "-" + UUID.randomUUID());
        try {
            Files.copy(file, copy, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
            rails.getLogger().severe(file.getFileName() + " could not be loaded: " + problem + ". Recovery copy: " + copy.getFileName());
        } catch (IOException failure) {
            rails.getLogger().severe(file.getFileName() + " has a YAML error at " + problem + " and could not be copied (" + failure.getMessage() + ").");
        }
    }

    private void recoverFiles() {
        Path folder = rails.getDataFolder().toPath();
        if (rails.fares == null && Files.isRegularFile(folder.resolve("fares.yml"))) {
            openFares();
            if (rails.fares != null) rails.getLogger().info("Fare ledger restored. Sales and fare edits resumed.");
        }
        if (rails.lines == null && Files.isRegularFile(folder.resolve("lines.yml"))) {
            try {
                rails.lines = new TrainLines(rails);
                rails.lines.start();
                rails.getLogger().info("Timetable restored. Scheduled services resumed.");
            } catch (Exception failure) { rails.getLogger().severe("Cannot restore lines.yml: " + failure); }
        }
        if (rails.lines != null) try { rails.lines.reloadSuspended(); }
        catch (Exception failure) { rails.getLogger().severe("Cannot reload suspended timetable: " + failure); }
        Path riders = folder.resolve("riders.yml");
        if (rails.rides != null && rails.rides.problem() != null && Files.isRegularFile(riders) && rails.core.data().yaml().problem(riders.toFile()) == null) {
            rails.rides = new RideCounts(riders, rails.core.data().files());
            if (rails.rides.problem() == null) rails.getLogger().info("Rider ledger restored. Counting resumed.");
        }
        for (UUID world : List.copyOf(rails.brokenNetworks)) {
            Path file = rails.networkFile(world);
            if (!Files.isRegularFile(file)) continue;
            try {
                Network repaired = Network.load(Files.readAllBytes(file));
                repaired.mergeSurvey(rails.networks.get(world));
                rails.networks.put(world, repaired);
                rails.brokenNetworks.remove(world);
                rails.routes.clear();
                rails.getLogger().info("Restored " + file.getFileName() + ". Map saving resumed.");
            } catch (IOException | RuntimeException failure) { rails.getLogger().warning("Map still unreadable: " + file); }
        }
    }

    String load() {
        List<Boolean> listed = RailsCommand.listing(rails.getConfig());
        String problem = readConfig(rails.core.data().yaml(), rails.owner, rails.configLoaded);
        if (problem != null && rails.configLoaded) return problem;
        if (rails.core != null && rails.getConfig().getBoolean("fares.enabled", true) && rails.economy() == null)
            rails.getLogger().info("Station fares are inactive until a Vault economy is available.");
        if (rails.configLoaded && rails.rankingsReady) recoverFiles();
        if (rails.core != null) updateTutorial();
        rails.configLoaded = true;
        rails.refreshIfChanged(listed);
        rails.favoritesLimit = Math.clamp(rails.getConfig().getInt("favorites.max-per-world", 18), 0, 54);
        if (rails.lang != null) rails.lang.reload();
        String oldHeader = rails.header;
        rails.header = rails.getConfig().getString("sign-header", "[rails]").strip();
        if (rails.getDataFolder() != null) loadHeaders(oldHeader);
        rails.cap = Math.clamp(ConfigNumbers.read(rails.getConfig(), "speed.cap", 1.5), 0.1, 4.0);
        rails.defaultSpeed = Math.clamp(ConfigNumbers.read(rails.getConfig(), "speed.default", 0.4), 0.05, rails.cap);
        rails.slowBeforeCurves = rails.getConfig().getBoolean("speed.slow-before-curves", true);
        rails.signsOff = !RailSwitches.on(rails.getConfig(), RailSwitches.SIGNS);
        rails.destinationsOff = !RailSwitches.on(rails.getConfig(), RailSwitches.DESTINATIONS);
        rails.linesOff = !RailSwitches.on(rails.getConfig(), RailSwitches.LINES);
        rails.curveSpeed = Math.clamp(ConfigNumbers.read(rails.getConfig(), "speed.curve-speed", 0.4), 0.05, rails.cap);
        rails.lookahead = Math.clamp(rails.getConfig().getInt("speed.lookahead", 3), 1, 8);
        Map<Material, Double> blockSpeeds = new EnumMap<>(Material.class);
        var blocks = RailSwitches.on(rails.getConfig(), RailSwitches.SPEED_BLOCKS) ? rails.getConfig().getConfigurationSection("speed.blocks") : null;
        if (blocks != null) {
            for (String key : blocks.getKeys(false)) {
                double speed = blocks.getDouble(key);
                if (!Double.isFinite(speed) || speed <= 0) continue;
                String name = key.toUpperCase(Locale.ROOT);
                if (name.startsWith("*")) {
                    String suffix = name.substring(1);
                    for (Material material : Material.values()) if (material.isBlock() && material.name().endsWith(suffix)) blockSpeeds.put(material, Math.min(speed, rails.cap));
                } else {
                    Material material = Material.matchMaterial(name);
                    if (material != null && material.isBlock()) blockSpeeds.put(material, Math.min(speed, rails.cap));
                    else rails.getLogger().warning("speed.blocks: unknown block " + key);
                }
            }
        }
        rails.blockSpeeds = blockSpeeds;
        rails.pushMobs = rails.getConfig().getBoolean("collisions.push-mobs", true);
        rails.mobDamage = Math.max(0, ConfigNumbers.read(rails.getConfig(), "collisions.mob-damage", 4));
        rails.pushSpeed = Math.max(0, ConfigNumbers.read(rails.getConfig(), "collisions.min-speed", 0.25));
        rails.passPlayers = rails.getConfig().getBoolean("collisions.pass-through-players", true);
        rails.emptyPickup = rails.getConfig().getBoolean("collisions.empty-carts-pick-up-mobs", false);
        rails.returnOnExit = rails.getConfig().getBoolean("pickup.on-exit", true);
        rails.returnOnBreak = rails.getConfig().getBoolean("pickup.on-break", true);
        rails.speedometer = rails.getConfig().getBoolean("speedometer", true);
        rails.arrivalTitle = rails.getConfig().getBoolean("arrival.title", true);
        rails.waitForPlatform = rails.getConfig().getBoolean("stations.wait-for-free-platform", true);
        rails.platformWaitMillis = Math.clamp(rails.getConfig().getInt("stations.max-platform-wait-seconds", 60), 5, 600) * 1000L;
        rails.announceNextStop = rails.getConfig().getBoolean("lines.announce-next-stop", true);
        rails.keepLineChunks = rails.getConfig().getBoolean("lines.keep-chunks-loaded", true);
        rails.maxKeptCarts = Math.clamp(rails.getConfig().getInt("lines.max-kept-carts", 16), 1, 128);
        rails.arrivalClear = rails.getConfig().getBoolean("arrival.clear-destination", true);
        rails.cartBlocks.load(rails.getConfig().getConfigurationSection("cart-blocks"), rails.getLogger());
        if (rails.trains != null) rails.trains.load(rails.getConfig().getConfigurationSection("trains"), rails.cap);
        String payee = rails.getConfig().getString("fares.payee", "").strip();
        if (!payee.isEmpty() && rails.economy() != null && rails.core.compat().platform().getOfflinePlayerIfCached(payee) == null)
            rails.getLogger().warning("Fare payee is unknown: " + payee + ". Riders are not charged until this player has joined the server once.");
        rails.routing = rails.getConfig().getBoolean("routing.enabled", true);
        rails.routingLimit = Math.clamp(rails.getConfig().getInt("routing.search-limit", 4000), 100, 50_000);
        rails.routes.clear();
        rails.signCache.clear();
        rails.rankingsOff = !RailSwitches.on(rails.getConfig(), RailSwitches.RANKINGS);
        rails.applyRankings();
        return problem;
    }
}
