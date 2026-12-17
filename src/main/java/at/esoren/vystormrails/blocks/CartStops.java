package at.esoren.vystormrails.blocks;

import at.esoren.vystormrails.track.Track;
import at.esoren.vystormrails.track.TrackLookup;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Rail;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * Cart blocks that stop a cart and send it on later: signals, elevators and spin blocks, with their per-tick
 * steps. Split out of {@link CartBlocks}; the state stays there. Server thread (Folia: the cart's region thread) only.
 */
final class CartStops {
    private final CartBlocks blocks;

    CartStops(CartBlocks blocks) { this.blocks = blocks; }

    /** Signal rail: the cart waits while the signal says stop. False when this rail is no signal. */
    boolean signal(Minecart cart, Block rail, BlockFace heading, double speed) {
        if (blocks.signalBlock == null || rail.getRelative(BlockFace.DOWN).getType() != blocks.signalBlock
                || !blocks.permitted(rail.getRelative(BlockFace.DOWN))) return false;
        BlockFace onwards = rail.getBlockData() instanceof Rail data ? Track.onwards(data.getShape(), heading) : heading;
        String stop = onwards == null ? null : signalStop(cart, rail, onwards);
        if (stop != null) {
            hold(cart, rail);
            blocks.signals.put(cart.getUniqueId(), new CartBlocks.Signal(rail, onwards, Math.max(speed, 0.3), 0, stop));
            tellRiders(cart, stop);
            rail.getWorld().playSound(rail.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.7f);
        }
        return true;
    }

    /** Elevator: the track at the far end of the scaffolding column (above or below), carts ride there. */
    boolean startLift(Minecart cart, Block rail, Block column, BlockFace heading, double speed) {
        Block best = null;
        BlockFace bestFace = null;
        for (int direction : new int[] {1, -1}) {
            for (int dy = direction; Math.abs(dy) <= blocks.liftHeight; dy += direction) {
                Block level = column.getRelative(0, dy, 0);
                if (level.getType() != blocks.liftBlock) break;
                for (BlockFace face : CartBlocks.SIDES) {
                    if (face == heading.getOppositeFace()) continue;
                    Block exit = level.getRelative(face);
                    if (!TrackLookup.loaded(blocks.work, exit)) continue;
                    if (!Track.isRail(exit.getType())) continue;
                    int distance = Math.abs(exit.getY() - rail.getY());
                    int bestDistance = best == null ? -1 : Math.abs(best.getY() - rail.getY());
                    if (distance > bestDistance || distance == bestDistance && face == heading) { best = exit; bestFace = face; }
                }
            }
        }
        if (best == null) return false;
        hold(cart, rail);
        blocks.compat.passengers().teleportRetainingPassengers(cart, column.getLocation().add(0.5, cart.getLocation().getY() - rail.getY(), 0.5).setDirection(cart.getLocation().getDirection()));
        cart.setGravity(false);
        double targetY = best.getY() + 0.0625;
        blocks.lifts.put(cart.getUniqueId(), new CartBlocks.Lift(column.getX(), column.getZ(), targetY, targetY > cart.getLocation().getY() ? blocks.liftSpeed : -blocks.liftSpeed,
                best.getLocation().add(0.5, 0.0625, 0.5), bestFace, Math.max(speed, 0.3)));
        rail.getWorld().playSound(rail.getLocation(), Sound.BLOCK_CHAIN_PLACE, 0.8f, 0.8f);
        return true;
    }

    /** Why a cart must wait at this signal: "signal-red" while the signal block is powered, "signal-occupied" while
     *  another cart is on the next rails ahead; null when the way is clear. */
    private String signalStop(Minecart cart, Block rail, BlockFace onwards) {
        Block signal = rail.getRelative(BlockFace.DOWN);
        if (signal.isBlockPowered() || signal.isBlockIndirectlyPowered()) return "signal-red";
        Block at = rail;
        BlockFace heading = onwards;
        for (int i = 0; i < blocks.clearAhead && heading != null; i++) {
            Block side = at.getRelative(heading);
            if (!TrackLookup.loaded(blocks.work, side)) break; // unloaded, or another region on Folia
            Block next = TrackLookup.railAt(blocks.work, side);
            if (next == null) next = TrackLookup.railAt(blocks.work, side.getRelative(BlockFace.UP));
            if (next == null) next = TrackLookup.railAt(blocks.work, side.getRelative(BlockFace.DOWN));
            if (next == null) break;
            for (Minecart other : blocks.compat.platform().getNearbyEntitiesByType(next.getWorld(), Minecart.class, next.getLocation().add(0.5, 0.5, 0.5), 0.4, 0.8, 0.4))
                if (!other.getUniqueId().equals(cart.getUniqueId()) && (blocks.trains == null || !blocks.trains.sameTrain(cart.getUniqueId(), other.getUniqueId())))
                    return "signal-occupied";
            heading = next.getBlockData() instanceof Rail data ? Track.onwards(data.getShape(), heading) : heading;
            at = next;
        }
        return null;
    }

    void tellRiders(Minecart cart, String key) {
        tellCar(cart, key);
        if (blocks.trains != null && blocks.trains.coupled(cart.getUniqueId()))
            for (UUID id : blocks.trains.train(cart.getUniqueId()))
                if (!id.equals(cart.getUniqueId()) && Bukkit.getEntity(id) instanceof Minecart other && blocks.work.mine(other)) tellCar(other, key);
    }

    private void tellCar(Minecart cart, String key) {
        for (Entity rider : cart.getPassengers()) if (rider instanceof Player player) blocks.notice.accept(player, key);
    }

    void hold(Minecart cart, Block rail) {
        cart.setVelocity(new Vector());
        Location center = rail.getLocation().add(0.5, cart.getLocation().getY() - rail.getY(), 0.5);
        center.setYaw(cart.getLocation().getYaw());
        blocks.compat.passengers().teleportRetainingPassengers(cart, center);
    }

    private static void launch(Minecart cart, BlockFace direction, double speed) {
        cart.setGravity(true);
        cart.setMaxSpeed(Math.max(cart.getMaxSpeed(), speed));
        cart.setVelocity(direction.getDirection().multiply(speed));
    }

    void tickSpin(Minecart cart) {
        UUID id = cart.getUniqueId();
        CartBlocks.Spin spin = blocks.spins.get(id);
        if (spin == null) return;
        if (spin.ticksLeft() % 5 == 0 && !blocks.permitted(cart.getLocation().getBlock().getRelative(BlockFace.DOWN))) { blocks.spins.remove(id); return; }
        if (spin.ticksLeft() <= 0) {
            blocks.spins.remove(id);
            launch(cart, spin.onwards(), spin.speed());
            return;
        }
        cart.setVelocity(new Vector());
        cart.setRotation(cart.getLocation().getYaw() + 360f / blocks.spinTicks, cart.getLocation().getPitch());
        Location at = cart.getLocation();
        at.getWorld().spawnParticle(Particle.FLAME, at.clone().add(0, 0.2, 0), 2, 0.4, 0.05, 0.4, 0.01);
        blocks.spins.put(id, new CartBlocks.Spin(spin.ticksLeft() - 1, spin.onwards(), spin.speed()));
    }

    void tickLift(Minecart cart) {
        UUID id = cart.getUniqueId();
        CartBlocks.Lift lift = blocks.lifts.get(id);
        if (lift == null) return;
        Location at = cart.getLocation();
        double y = at.getY() + lift.step();
        if ((int) Math.floor(y) != at.getBlockY() && !blocks.permitted(at.getWorld().getBlockAt(lift.x(), (int) Math.floor(y), lift.z()))) {
            blocks.lifts.remove(id);
            cart.setGravity(true);
            return;
        }
        if (lift.step() > 0 ? y >= lift.targetY() : y <= lift.targetY()) {
            blocks.lifts.remove(id);
            Location exit = lift.exit().clone();
            exit.setYaw(at.getYaw());
            blocks.compat.passengers().teleportRetainingPassengers(cart, exit);
            launch(cart, lift.onwards(), lift.speed());
            exit.getWorld().playSound(exit, Sound.BLOCK_CHAIN_BREAK, 0.6f, 1.2f);
            return;
        }
        cart.setVelocity(new Vector());
        blocks.compat.passengers().teleportRetainingPassengers(cart, new Location(at.getWorld(), lift.x() + 0.5, y, lift.z() + 0.5, at.getYaw(), at.getPitch()));
    }

    /** Waiting carts check their signal every 5 ticks and leave once it is clear (or the signal block is gone). */
    void tickSignal(Minecart cart) {
        UUID id = cart.getUniqueId();
        CartBlocks.Signal signal = blocks.signals.get(id);
        if (signal == null) return;
        int waited = signal.waited() + 1;
        if (waited % 5 == 0) {
            Block rail = signal.rail();
            boolean gone = blocks.signalBlock == null || !Track.isRail(rail.getType()) || rail.getRelative(BlockFace.DOWN).getType() != blocks.signalBlock
                    || !blocks.permitted(rail.getRelative(BlockFace.DOWN));
            String stop = gone ? null : signalStop(cart, rail, signal.onwards());
            if (stop == null) {
                blocks.signals.remove(id);
                launch(cart, signal.onwards(), signal.speed());
                rail.getWorld().playSound(rail.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, 1.4f);
                return;
            }
            if (!stop.equals(signal.reason()) || waited % 600 == 0) tellRiders(cart, stop);
            signal = new CartBlocks.Signal(rail, signal.onwards(), signal.speed(), waited, stop);
        }
        cart.setVelocity(new Vector());
        blocks.signals.put(id, new CartBlocks.Signal(signal.rail(), signal.onwards(), signal.speed(), waited, signal.reason()));
    }
}
