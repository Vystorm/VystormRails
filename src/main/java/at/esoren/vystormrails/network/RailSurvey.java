package at.esoren.vystormrails.network;

import at.esoren.vystormrails.RailsPlugin;
import at.esoren.vystormrails.RegionWork;
import at.esoren.vystormrails.track.Track;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.world.ChunkLoadEvent;

/**
 * Survey loaded chunks incrementally, without keeping any chunk loaded. The global clock picks the chunk; the 16
 * columns of each tick are read on the thread that owns the chunk (1.27.0, Folia), one slice at a time. On Paper,
 * Purpur and Spigot the slice runs at once, as before.
 * Internal, not API.
 */
public final class RailSurvey {
    private record Key(UUID world, int x, int z) {}
    /** Ticks a slice may wait for its region before the chunk is given up (Folia only; Paper runs it at once). */
    private static final int SLICE_TIMEOUT = 200;
    private final RailsPlugin plugin;
    private final Queue<Key> queue = new ConcurrentLinkedQueue<>();
    private final Set<Key> pending = ConcurrentHashMap.newKeySet();
    private volatile Key active;
    private volatile ChunkSnapshot snapshot;
    private volatile int column, completed;
    /** The slice handed to a region and not run yet (0: none); a late slice of a given-up chunk does nothing. */
    private volatile long inFlight;
    private long slices;
    private int waited;

    /** Internal, not API. */
    public RailSurvey(RailsPlugin plugin) { this.plugin = plugin; }

    /** Internal, not API. */
    public void start() {
        plugin.core().priority().stages().handle(plugin.owner, ChunkLoadEvent.class,
                Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage.OBSERVE, this::loaded);
        for (World world : plugin.getServer().getWorlds()) for (Chunk chunk : world.getLoadedChunks()) enqueue(chunk);
    }

    private void loaded(ChunkLoadEvent event) { enqueue(event.getChunk()); }

    private void enqueue(Chunk chunk) {
        Key key = new Key(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
        if (pending.add(key)) queue.add(key);
    }

    /** Internal, not API. */
    public void tick() {
        if (inFlight != 0) {
            if (++waited < SLICE_TIMEOUT) return;
            inFlight = 0;
            finish();
        }
        if (active == null) active = queue.poll();
        Key chunk = active;
        if (chunk == null) return;
        World world = plugin.getServer().getWorld(chunk.world());
        if (world == null) { finish(); return; }
        long slice = ++slices;
        inFlight = slice;
        waited = 0;
        RegionWork work = plugin.work();
        (work == null ? RegionWork.INLINE : work).place(world, chunk.x(), chunk.z(), () -> {
            try { if (inFlight == slice) slice(world, chunk); }
            finally { if (inFlight == slice) inFlight = 0; }
        });
    }

    /** One tick's 16 columns of the active chunk, on the thread that owns it. */
    private void slice(World world, Key chunk) {
        if (!world.isChunkLoaded(chunk.x(), chunk.z())) { finish(); return; }
        if (snapshot == null) snapshot = world.getChunkAt(chunk.x(), chunk.z()).getChunkSnapshot(false, false, false);
        Network network = plugin.network(world);
        for (int end = column + 16; column < end; column++) {
            int x = column & 15, z = column >> 4;
            int wx = chunk.x() * 16 + x, wz = chunk.z() * 16 + z;
            for (int y = world.getMinHeight(); y < world.getMaxHeight(); y++) {
                var material = snapshot.getBlockType(x, y, z);
                if (Track.isRail(material) && Track.isRail(world.getBlockAt(wx, y, wz).getType())) { network.add(wx, wz); }
                else if (material.name().endsWith("_SIGN")) {
                    Block block = world.getBlockAt(wx, y, wz);
                    plugin.indexSign(block);
                }
            }
        }
        if (column == 256) {
            completed++;
            if (queue.isEmpty() || completed % 100 == 0)
                plugin.getLogger().info("Rail survey: " + completed + " chunks scanned, " + queue.size() + " waiting, " + plugin.oldHeaderCount() + " signs with previous headers.");
            finish();
        }
    }

    private void finish() {
        Key done = active;
        if (done != null) pending.remove(done);
        active = null;
        snapshot = null;
        column = 0;
    }
}
