package at.esoren.vystormrails.track;

import at.esoren.vystormrails.RegionWork;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Rail;

/**
 * Reads track out of the world: the rail at a block and whether a bend lies ahead. Only blocks this thread may read
 * count as loaded, so every method gets the caller's {@link RegionWork}. Server thread (Folia: the block's region
 * thread) only. The geometry itself is in {@link Track}.
 * Internal, not API.
 */
public final class TrackLookup {
    private TrackLookup() {}

    /** The rail at this block, or the one in the block above when a cart's position rounds down into the support. Internal, not API. */
    public static Block railAt(RegionWork work, Block block) {
        if (!loaded(work, block)) return null;
        if (Track.isRail(block.getType())) return block;
        Block up = block.getRelative(BlockFace.UP);
        return Track.isRail(up.getType()) ? up : null;
    }

    /** Internal, not API. */
    public static boolean loaded(RegionWork work, Block block) {
        // Folia (1.27.0): a chunk of another region counts as not loaded, this thread may not read it
        return work.mine(block.getWorld(), block.getX() >> 4, block.getZ() >> 4) && block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4);
    }

    /** Internal, not API. */
    public static boolean bendAhead(RegionWork work, Block rail, BlockFace heading, int lookahead, java.util.function.Predicate<Block> launches) {
        if (rail.getBlockData() instanceof Rail data && (Track.curve(data.getShape()) || Track.slope(data.getShape()))) return true;
        Block at = rail;
        for (int i = 0; i < lookahead; i++) {
            Block next = railAt(work, at.getRelative(heading));
            if (next == null) {
                next = railAt(work, at.getRelative(heading).getRelative(BlockFace.UP));
                if (next == null) next = railAt(work, at.getRelative(heading).getRelative(BlockFace.DOWN));
            }
            if (next == null) return i == 0 && !launches.test(at); // track ends right ahead: brake, unless it is a jump
            if (next.getBlockData() instanceof Rail data && (Track.curve(data.getShape()) || Track.slope(data.getShape()))) return true;
            at = next;
        }
        return false;
    }
}
