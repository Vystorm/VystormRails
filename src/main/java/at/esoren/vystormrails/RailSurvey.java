package at.esoren.vystormrails;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.world.ChunkLoadEvent;

/** Survey loaded chunks incrementally, without keeping any chunk loaded. */
final class RailSurvey {
    private record Key(UUID world, int x, int z) {}
    private final RailsPlugin plugin;
    private final ArrayDeque<Key> queue = new ArrayDeque<>();
    private final Set<Key> pending = new HashSet<>();
    private Key active;
    private ChunkSnapshot snapshot;
    private int column, completed;

    RailSurvey(RailsPlugin plugin) { this.plugin = plugin; }

    void start() {
        plugin.core().priority().stages().handle(plugin.owner, ChunkLoadEvent.class,
                Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage.OBSERVE, this::loaded);
        for (World world : plugin.getServer().getWorlds()) for (Chunk chunk : world.getLoadedChunks()) enqueue(chunk);
    }

    private void loaded(ChunkLoadEvent event) { enqueue(event.getChunk()); }

    private void enqueue(Chunk chunk) {
        Key key = new Key(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
        if (pending.add(key)) queue.add(key);
    }

    void tick() {
        if (active == null) active = queue.poll();
        if (active == null) return;
        World world = plugin.getServer().getWorld(active.world());
        if (world == null || !world.isChunkLoaded(active.x(), active.z())) { finish(); return; }
        if (snapshot == null) snapshot = world.getChunkAt(active.x(), active.z()).getChunkSnapshot(false, false, false);
        Network network = plugin.network(world);
        for (int end = column + 16; column < end; column++) {
            int x = column & 15, z = column >> 4;
            int wx = active.x() * 16 + x, wz = active.z() * 16 + z;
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
        pending.remove(active);
        active = null;
        snapshot = null;
        column = 0;
    }
}
