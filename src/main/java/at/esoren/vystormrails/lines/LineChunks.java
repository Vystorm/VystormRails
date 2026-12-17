package at.esoren.vystormrails.lines;

import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Logger;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

/**
 * Carts on a scheduled line keep running when nobody is near (1.27.0, {@code lines.keep-chunks-loaded}): every second
 * the chunk of each line cart (and of every cart of its train) and the chunk it heads into get a plugin chunk ticket;
 * chunks no line cart needs any more lose theirs. At most {@code lines.max-kept-carts} carts are served. The chunks are
 * written to {@code kept-chunks.yml} so that after a restart they load again, their carts come back and the line goes
 * on; a restored chunk without a line cart is let go after {@link #GRACE_MILLIS}. Server thread only, except the write.
 * Internal, not API.
 */
public final class LineChunks {
    static final long GRACE_MILLIS = 30_000;

    /** A chunk of a world. Internal, not API. */
    public record Spot(UUID world, int x, int z) {}

    /** Where a line cart is (block coordinates) and where it heads (block delta per tick). Internal, not API. */
    public record Car(UUID world, double x, double z, double vx, double vz) {}

    private final Plugin owner;
    private final Path file;
    private final AtomicFilesInterface files;
    private final Logger logger;
    private final Set<Spot> held = new HashSet<>();
    private final Set<Spot> restored = new HashSet<>();
    private long restoredUntil;
    private Set<Spot> saved = Set.of();

    /** Internal, not API. */
    public LineChunks(Plugin owner, Path file, AtomicFilesInterface files, Logger logger) {
        this.owner = owner; this.file = file; this.files = files; this.logger = logger;
    }

    /**
     * The chunks the given carts need: the chunk each one is in and the one its movement leads into (looked 8 blocks
     * ahead), for the first {@code maxCarts} carts. Pure.
     * Internal, not API.
     */
    public static Set<Spot> wanted(List<List<Car>> trains, int maxCarts) {
        Set<Spot> out = new LinkedHashSet<>();
        int served = 0;
        for (List<Car> train : trains) {
            if (served >= maxCarts) break;
            served++;
            for (Car car : train) {
                out.add(new Spot(car.world(), floorChunk(car.x()), floorChunk(car.z())));
                double length = Math.hypot(car.vx(), car.vz());
                if (length < 0.01) continue;
                out.add(new Spot(car.world(), floorChunk(car.x() + car.vx() / length * 8), floorChunk(car.z() + car.vz() / length * 8)));
            }
        }
        return out;
    }

    private static int floorChunk(double block) { return (int) Math.floor(block) >> 4; }

    /** Loads the chunks kept before the last stop, so their line carts come back. Internal, not API. */
    public void restore(long now) {
        if (file == null || !Files.isRegularFile(file)) return;
        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8)); }
        catch (Exception broken) { logger.warning("kept-chunks.yml could not be read, line carts far from players wait until a player comes near: " + broken); return; }
        for (String row : yaml.getStringList("chunks")) {
            String[] part = row.split(" ");
            try {
                Spot spot = new Spot(UUID.fromString(part[0]), Integer.parseInt(part[1]), Integer.parseInt(part[2]));
                World world = owner.getServer().getWorld(spot.world());
                if (world == null) continue;
                world.addPluginChunkTicket(spot.x(), spot.z(), owner);
                held.add(spot);
                restored.add(spot);
            } catch (RuntimeException skipped) { /* a hand-edited row; ignored */ }
        }
        restoredUntil = now + GRACE_MILLIS;
        saved = Set.copyOf(held);
    }

    /** Moves the tickets to the chunks the carts need now; returns what to save, or null when nothing changed. Internal, not API. */
    public Set<Spot> update(Set<Spot> wanted, long now) {
        Set<Spot> target = new HashSet<>(wanted);
        if (now < restoredUntil) target.addAll(restored); else restored.clear();
        for (Iterator<Spot> it = held.iterator(); it.hasNext(); ) {
            Spot spot = it.next();
            if (target.contains(spot)) continue;
            World world = owner.getServer().getWorld(spot.world());
            if (world != null) world.removePluginChunkTicket(spot.x(), spot.z(), owner);
            it.remove();
        }
        for (Spot spot : target) {
            if (held.contains(spot)) continue;
            World world = owner.getServer().getWorld(spot.world());
            if (world == null) continue;
            world.addPluginChunkTicket(spot.x(), spot.z(), owner);
            held.add(spot);
        }
        Set<Spot> chunks = Set.copyOf(wanted);
        if (now < restoredUntil || chunks.equals(saved)) return null;
        saved = chunks;
        return chunks;
    }

    /** Lets every chunk go (feature switched off, plugin stops); the file keeps the last state for the next start. Internal, not API. */
    public void release() {
        for (Spot spot : held) {
            World world = owner.getServer().getWorld(spot.world());
            if (world != null) world.removePluginChunkTicket(spot.x(), spot.z(), owner);
        }
        held.clear();
        restored.clear();
    }

    /** Forgets the saved chunks (feature switched off): the next start loads nothing. Internal, not API. */
    public Set<Spot> clearSaved() {
        if (saved.isEmpty()) return null;
        saved = Set.of();
        return Set.of();
    }

    /** Internal, not API. */
    public int held() { return held.size(); }

    /** The file content for {@link #write}. Internal, not API. */
    public static byte[] encode(Set<Spot> chunks) {
        YamlConfiguration yaml = new YamlConfiguration();
        List<String> rows = new ArrayList<>();
        for (Spot spot : chunks) rows.add(spot.world() + " " + spot.x() + " " + spot.z());
        Collections.sort(rows);
        yaml.options().setHeader(List.of("Chunks Vystorm Rails keeps loaded for carts on scheduled lines (lines.keep-chunks-loaded).",
                "Written by the plugin; loaded again after a restart so the lines go on."));
        yaml.set("chunks", rows);
        return yaml.saveToString().getBytes(StandardCharsets.UTF_8);
    }

    /** Internal, not API. */
    public void write(byte[] bytes) {
        try { Files.createDirectories(file.getParent()); files.write(file, bytes); }
        catch (Exception failure) { logger.warning("kept-chunks.yml could not be written: " + failure); }
    }
}
