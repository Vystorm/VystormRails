package at.esoren.vystormrails;

import Vystorm.vystorm_core.schedule.TaskGroup;
import Vystorm.vystorm_core.schedule.TaskGroupInterface;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.scheduler.BukkitTask;

/**
 * Hands work about one cart or one chunk to the thread that owns it (1.27.0, Folia). On Paper, Purpur and Spigot there
 * is one main thread that owns everything: the work runs at once, in the same order and tick as before. On Folia it
 * runs on the next tick of the cart's or chunk's region thread. Without a task group (unit tests) everything runs at
 * once.
 * Internal, not API.
 */
public final class RegionWork {
    /** True on Folia; read once, when the class loads (before any hub exists, so the static call stays). */
    static final boolean FOLIA = threaded();

    private static boolean threaded() {
        try { return TaskGroup.regionThreaded(); }
        catch (RuntimeException | LinkageError old) { return false; }
    }

    /** Work handed on but not run yet, by key: a slow region does not get the same work twice. */
    private final Set<Object> queued = ConcurrentHashMap.newKeySet();
    private final TaskGroup tasks;
    /** Core's task part ({@code core.tasks()}): answers which thread owns an entity or a chunk. */
    private final TaskGroupInterface threads;

    RegionWork(TaskGroupInterface threads, TaskGroup tasks) { this.threads = threads; this.tasks = tasks; }

    /** Runs everything at once (tests, and objects created without a plugin). Internal, not API. */
    public static final RegionWork INLINE = new RegionWork(TaskGroupInterface.DEFAULT, null);

    /** True when this thread may touch the entity: always outside Folia. Internal, not API. */
    public boolean mine(Entity entity) { return !FOLIA || threads.owns(entity); }

    /** True when this thread may touch the location's chunk: always outside Folia. */
    boolean mine(Location at) { return !FOLIA || threads.owns(at); }

    /** True when this thread may touch chunk chunkX/chunkZ of the world: always outside Folia. Internal, not API. */
    public boolean mine(World world, int chunkX, int chunkZ) {
        return !FOLIA || threads.owns(new Location(world, chunkX << 4, 0, chunkZ << 4));
    }

    /**
     * Runs {@code work} for the cart on the thread that owns it: at once when this thread does, otherwise on its next
     * tick (once per key until it ran). {@code gone} (may be null) runs instead when the cart left the world first.
     * False when the same work for this key is still waiting to run: then neither {@code work} nor {@code gone} runs.
     * Internal, not API.
     */
    public boolean cart(Entity cart, Object key, Runnable work, Runnable gone) {
        if (tasks == null || mine(cart)) { work.run(); return true; }
        if (!queued.add(key)) return false;
        BukkitTask task = tasks.entityLater(cart, -1, () -> { queued.remove(key); work.run(); },
                () -> { queued.remove(key); if (gone != null) gone.run(); });
        if (task == null) {
            queued.remove(key);
            if (gone != null) gone.run();
        }
        return true;
    }

    /** Runs {@code work} on the thread that owns chunk chunkX/chunkZ: at once when this thread does, else on its next tick. Internal, not API. */
    public void place(World world, int chunkX, int chunkZ, Runnable work) {
        if (tasks == null || mine(world, chunkX, chunkZ)) { work.run(); return; }
        tasks.region(world, chunkX, chunkZ, work);
    }

    /** Runs {@code work} where global bookkeeping may happen: at once on the main thread, else on the global thread. */
    void global(Runnable work) {
        if (tasks == null) { work.run(); return; }
        tasks.runGlobal(work);
    }

    /** Key for {@link #cart}: one kind of work for one cart. Internal, not API. */
    public record Key(String kind, Object id) {}
}
