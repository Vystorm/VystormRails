package at.esoren.vystormrails;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Minecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;

final class LiteMode implements Listener {
    static final String MESSAGE = "Running in Lite mode. Install Vystorm Core for menus, settings and more: https://www.spigotmc.org/resources/vystorm-core.139848/";

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        if (event.getPlayer().isOp()) event.getPlayer().sendMessage(MESSAGE);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMove(VehicleMoveEvent event) {
        if (!(event.getVehicle() instanceof Minecart cart)) return;
        Location from = event.getFrom(), to = event.getTo();
        if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) return;
        Block rail = Track.railAt(to.getBlock());
        if (rail == null) return;
        double limit = speed(rail.getRelative(BlockFace.DOWN).getType());
        if (limit > 0.4) {
            var velocity = cart.getVelocity();
            BlockFace heading = Track.heading(velocity.getX(), velocity.getZ());
            if (heading == null) heading = Track.heading(to.getX() - from.getX(), to.getZ() - from.getZ());
            if (heading != null && Track.bendAhead(rail, heading, 3, block -> false)) limit = 0.4;
        }
        cart.setMaxSpeed(limit);
    }

    static double speed(Material support) {
        return switch (support) {
            case GOLD_BLOCK -> 1.2;
            case DIAMOND_BLOCK -> 1.5;
            case SOUL_SAND, SOUL_SOIL -> 0.15;
            default -> support.name().endsWith("COPPER") || support.name().endsWith("COPPER_BLOCK") ? 0.8 : 0.4;
        };
    }
}
