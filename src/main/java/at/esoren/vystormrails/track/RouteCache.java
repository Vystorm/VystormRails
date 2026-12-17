package at.esoren.vystormrails.track;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.block.BlockFace;

/**
 * Auto-routing results per world, junction, heading and destination. A result is only valid for the network revision
 * it was found in: a station sign placed, renamed or removed, or a rail placed or broken, changes the revision and
 * forgets the world's old results, so a cart never keeps following a way to a station that moved or was not there yet.
 * Server thread.
 * Internal, not API.
 */
public final class RouteCache {
    private record Entry(long revision, Optional<BlockFace> exit, String notice) {}

    private final Map<String, Entry> routes = new HashMap<>();
    private final int max;

    /** Internal, not API. */
    public RouteCache(int max) { this.max = max; }

    /** The cached exit (empty = no way) or null when nothing valid is cached for this revision of the world's network. Internal, not API. */
    public synchronized Optional<BlockFace> get(UUID world, long revision, String key) {
        Entry entry = routes.get(world + ":" + key);
        return entry == null || entry.revision() != revision ? null : entry.exit();
    }

    void put(UUID world, long revision, String key, BlockFace exit) {
        put(world, revision, key, exit, null);
    }

    /** Internal, not API. */
    public synchronized String notice(UUID world, String key) {
        Entry entry = routes.get(world + ":" + key);
        return entry == null ? null : entry.notice();
    }

    /** Internal, not API. */
    public synchronized void put(UUID world, long revision, String key, BlockFace exit, String notice) {
        if (routes.size() >= max) routes.clear();
        routes.put(world + ":" + key, new Entry(revision, Optional.ofNullable(exit), notice));
    }

    /** Internal, not API. */
    public synchronized void clear() { routes.clear(); }

    synchronized int size() { return routes.size(); }
}
