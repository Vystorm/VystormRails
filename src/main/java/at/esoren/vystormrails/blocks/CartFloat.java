package at.esoren.vystormrails.blocks;

import at.esoren.vystormrails.compat.CartCompat;
import at.esoren.vystormrails.RailsFlags;
import at.esoren.vystormrails.track.TrackLookup;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * Cart blocks off the track: sliding on ice with rider steering, floating on fluids like a boat, and the heat
 * protection that goes with floating. Split out of {@link CartBlocks}; the state stays there. Server thread (Folia: the
 * cart's or rider's thread) only.
 */
final class CartFloat {
    private final CartBlocks blocks;

    CartFloat(CartBlocks blocks) { this.blocks = blocks; }

    Block slideBlock(Block at) {
        Block below = at.getRelative(BlockFace.DOWN);
        return blocks.ground.containsKey(below.getType()) ? below : at;
    }

    Block floatBlock(Block at) {
        if (fluid(at)) return at;
        Block below = at.getRelative(BlockFace.DOWN);
        return fluid(below) ? below : null;
    }

    boolean fluid(Block block) {
        if (blocks.floatOn.isEmpty()) return false;
        Material type = block.getType();
        if (blocks.floatOn.contains(type)) return true;
        return blocks.floatOn.contains(Material.WATER) && (type == Material.BUBBLE_COLUMN || block.getBlockData() instanceof Waterlogged wet && wet.isWaterlogged());
    }

    void tickFloat(Minecart cart) {
        UUID id = cart.getUniqueId();
        if (!blocks.floating.contains(id)) return;
        Block at = cart.getLocation().getBlock();
        Block fluid = floatBlock(at);
        boolean denied = fluid != null && !blocks.permitted(fluid);
        if (fluid == null || denied || TrackLookup.railAt(blocks.work, at) != null) {
            blocks.floating.remove(id);
            cart.setGravity(true);
            blocks.fire.suppress(cart, false);
            if (!denied) {
                cart.setFireTicks(0);
                for (Entity rider : cart.getPassengers()) rider.setFireTicks(0);
            }
            return;
        }
        for (int i = 0; i < 8 && fluid(fluid.getRelative(BlockFace.UP)); i++) fluid = fluid.getRelative(BlockFace.UP);
        double surface = fluid.getY() + 0.875;
        Vector velocity = cart.getVelocity();
        velocity.setX(velocity.getX() * 0.96).setZ(velocity.getZ() * 0.96);
        velocity.setY(Math.clamp((surface - 0.3 - cart.getLocation().getY()) * 0.25, -0.15, 0.1));
        for (Entity rider : cart.getPassengers()) {
            rider.setFireTicks(0);
            if (rider instanceof Player player) velocity = paddle(player, velocity);
        }
        cart.setFireTicks(0);
        cart.setVelocity(velocity);
    }

    /** Boat controls: A/D turn, W speeds up to the float speed, S brakes. */
    private Vector paddle(Player player, Vector velocity) {
        CartCompat.Input input = blocks.controls.read(player);
        double speed = Math.hypot(velocity.getX(), velocity.getZ());
        if (input.isLeft() != input.isRight()) {
            if (speed > 0.01) velocity = turn(velocity, input.isLeft() ? 5 : -5);
        }
        if (input.isBackward()) velocity.setX(velocity.getX() * 0.85).setZ(velocity.getZ() * 0.85);
        else if (input.isForward() && speed < blocks.floatSpeed) {
            Vector push = speed > 0.02 ? velocity.clone().setY(0).normalize() : player.getLocation().getDirection().setY(0).normalize();
            velocity.add(push.multiply(0.03));
        }
        return velocity;
    }

    /** Riders of sliding carts steer with A/D, brake with S and push a little with W; on the rider's thread. */
    void steer(Player player) {
        {
            if (!(player.getVehicle() instanceof Minecart cart) || !blocks.changed.contains(cart.getUniqueId()) || !cart.isOnGround()) return;
            if (TrackLookup.railAt(blocks.work, cart.getLocation().getBlock()) != null || blocks.floating.contains(cart.getUniqueId())) return;
            if (!blocks.permitted(slideBlock(cart.getLocation().getBlock()))) {
                blocks.changed.remove(cart.getUniqueId());
                CartBlocks.restore(cart);
                return;
            }
            CartCompat.Input input = blocks.controls.read(player);
            Vector velocity = cart.getVelocity();
            double speed = Math.hypot(velocity.getX(), velocity.getZ());
            if (input.isLeft() != input.isRight() && speed > 0.01) velocity = turn(velocity, input.isLeft() ? blocks.steerDegrees : -blocks.steerDegrees);
            if (input.isBackward()) velocity.multiply(0.9);
            else if (input.isForward() && speed < blocks.pushSpeed) {
                Vector push = speed > 0.01 ? velocity.clone().setY(0).normalize() : player.getLocation().getDirection().setY(0).normalize();
                velocity.add(push.multiply(0.015));
            }
            cart.setVelocity(velocity);
        }
    }

    /** Rotates the horizontal part; positive degrees turn left as seen by someone moving along the vector. */
    static Vector turn(Vector velocity, double degrees) {
        double radians = Math.toRadians(degrees), cos = Math.cos(radians), sin = Math.sin(radians);
        double x = velocity.getX(), z = velocity.getZ();
        return new Vector(x * cos + z * sin, velocity.getY(), -x * sin + z * cos);
    }

    boolean onFluid(Entity cart) {
        if (blocks.floating.contains(cart.getUniqueId())) {
            if (blocks.flags == RailsFlags.NONE) return true;
            Block at = cart.getLocation().getBlock();
            Block liquid = floatBlock(at);
            return blocks.permitted(liquid == null ? at : liquid);
        }
        Block at = cart.getLocation().getBlock();
        return fluid(at) && blocks.permitted(at);
    }
}
