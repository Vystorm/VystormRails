package at.esoren.vystormrails.fares;

import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Tickets and fares: a station can charge a fare (Vault money) from every rider whose cart leaves it; a day ticket
 * makes all rides free for 24 hours. Fares are set per station name (admins: {@code /rails fare}); tickets are bought
 * with {@code /rails ticket}. Kept in {@code fares.yml}. Pure data, server thread.
 * Internal, not API.
 */
public final class Fares {
    private final Path file;
    private final Map<String, Double> fares = new TreeMap<>();
    private record Platform(UUID world, String name) {
        Platform { name = name.strip().toLowerCase(Locale.ROOT); }
    }

    private Map<Platform, Double> platforms = new HashMap<>();
    private final Map<UUID, Long> tickets = new HashMap<>();

    private final AtomicFilesInterface files;
    /**
     * Internal, not API. A fares.yml with a YAML error is copied aside first and read as empty.
     * @param files Core's file part, {@code api.data().files()}
     * @param yaml Core's YAML part, {@code api.data().yaml()}
     */
    public Fares(Path file, AtomicFilesInterface files, Vystorm.vystorm_core.config.YamlFilesInterface yaml) {
        this(file, files, yaml.loadData(file.toFile(), java.util.logging.Logger.getLogger("VystormRails")));
    }

    private Fares(Path file, AtomicFilesInterface files, YamlConfiguration y) {
        this.files = files;
        this.file = file;
        ConfigurationSection f = y.getConfigurationSection("fares");
        if (f != null) for (String key : f.getKeys(false)) {
            double amount = f.getDouble(key);
            if (Double.isFinite(amount) && amount > 0) fares.put(key, amount);
        }
        for (Map<?, ?> row : y.getMapList("world-fares")) {
            if (row.get("world") instanceof String world && row.get("station") instanceof String station
                    && row.get("amount") instanceof Number amount && Double.isFinite(amount.doubleValue()) && amount.doubleValue() >= 0)
                platforms.put(new Platform(UUID.fromString(world), station), amount.doubleValue());
        }
        ConfigurationSection t = y.getConfigurationSection("tickets");
        if (t != null) for (String key : t.getKeys(false)) try { tickets.put(UUID.fromString(key), t.getLong(key)); } catch (IllegalArgumentException ignored) { }
    }

    /** Internal, not API. */
    public static Fares open(Path file, AtomicFilesInterface storage) throws IOException {
        if (Files.exists(file)) {
            var yaml = new YamlConfiguration();
            try { yaml.load(file.toFile()); }
            catch (org.bukkit.configuration.InvalidConfigurationException failure) { throw new IOException(failure); }
            for (String section : List.of("fares", "tickets")) {
                if (!yaml.contains(section)) continue;
                var rows = yaml.getConfigurationSection(section);
                if (rows == null) throw new IOException("Invalid " + section + " section");
                for (String name : rows.getKeys(false)) {
                    if (section.equals("tickets")) UUID.fromString(name);
                    if (!(rows.get(name) instanceof Number number) || !Double.isFinite(number.doubleValue()) || number.doubleValue() < 0)
                        throw new IOException("Invalid " + section + " entry: " + name);
                }
            }
            if (yaml.contains("world-fares")) {
                var rows = yaml.getList("world-fares");
                if (rows == null) throw new IOException("Invalid world-fares section");
                for (Object value : rows) {
                    if (!(value instanceof Map<?, ?> row) || !(row.get("world") instanceof String world)
                            || !(row.get("station") instanceof String name) || name.isBlank()
                            || !(row.get("amount") instanceof Number amount) || !Double.isFinite(amount.doubleValue()) || amount.doubleValue() < 0)
                        throw new IOException("Invalid world fare");
                    UUID.fromString(world);
                }
            }
            return new Fares(file, storage, yaml);
        }
        return new Fares(file, storage, new YamlConfiguration());
    }

    static String key(String station) { return station == null ? "" : station.strip().toLowerCase(Locale.ROOT).replace('.', '_'); }

    /** Fare of a station (0 = free). Internal, not API. */
    public synchronized double fare(String station) { return fares.getOrDefault(key(station), 0.0); }

    /** Internal, not API. */
    public synchronized double fare(UUID world, String station) {
        return world == null ? fare(station) : platforms.getOrDefault(new Platform(world, station), fare(station));
    }

    /** Internal, not API. */
    public synchronized Map<String, Double> all(UUID world) {
        Map<String, Double> result = new TreeMap<>(fares);
        platforms.forEach((platform, amount) -> {
            if (platform.world().equals(world)) result.put(platform.name(), amount);
        });
        return result;
    }

    /** Internal, not API. */
    public synchronized void set(UUID world, String station, double amount) throws IOException {
        if (world == null) { set(station, amount); return; }
        Map<Platform, Double> updated = new HashMap<>(platforms);
        updated.put(new Platform(world, station), amount);
        save(fares, updated);
        platforms = updated;
    }

    synchronized Map<String, Double> all() { return Collections.unmodifiableMap(new java.util.TreeMap<>(fares)); }

    /** Internal, not API. */
    public synchronized void set(String station, double amount) throws IOException {
        if (key(station).isEmpty()) throw new IllegalArgumentException("station");
        Map<String, Double> updated = new TreeMap<>(fares);
        if (!Double.isFinite(amount) || amount <= 0) updated.remove(key(station)); else updated.put(key(station), amount);
        save(updated, platforms);
        fares.clear();
        fares.putAll(updated);
    }

    /** End of the player's day ticket, or 0 if none is valid at {@code now}. Internal, not API. */
    public synchronized long ticket(UUID player, long now) { long until = tickets.getOrDefault(player, 0L); return until > now ? until : 0; }

    /** Adds {@code hours} to the ticket (from now, or from its end while still valid); returns the new end. Internal, not API. */
    public synchronized long buy(UUID player, long now, int hours) throws IOException {
        long from = Math.max(now, tickets.getOrDefault(player, 0L));
        long until = from + hours * 3_600_000L;
        Long old = tickets.put(player, until);
        tickets.entrySet().removeIf(e -> e.getValue() <= now);
        try { save(fares, platforms); } catch (IOException failure) { if (old == null) tickets.remove(player); else tickets.put(player, old); throw failure; }
        return until;
    }

    /** Internal, not API. */
    public void recordPayout(UUID rider, String payee, double amount, String station, UUID world) throws IOException {
        var entry = new YamlConfiguration();
        entry.set("time", java.time.Instant.now().toString());
        entry.set("rider", rider.toString());
        entry.set("payee", payee);
        entry.set("amount", amount);
        entry.set("station", station);
        if (world != null) entry.set("world", world.toString());
        Path folder = file.resolveSibling("unpaid-fares");
        Files.createDirectories(folder);
        files.write(folder.resolve(UUID.randomUUID() + ".yml"), entry.saveToString().getBytes(StandardCharsets.UTF_8));
    }

    private void save(Map<String, Double> prices, Map<Platform, Double> local) throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        y.createSection("fares");
        prices.forEach((station, amount) -> y.set("fares." + station, amount));
        y.set("world-fares", local.entrySet().stream().map(entry -> Map.of("world", entry.getKey().world().toString(),
                "station", entry.getKey().name(), "amount", entry.getValue())).toList());
        y.createSection("tickets");
        tickets.forEach((player, until) -> y.set("tickets." + player, until));
        Files.createDirectories(file.getParent());
        files.write(file, y.saveToString().getBytes(StandardCharsets.UTF_8));
    }
}
