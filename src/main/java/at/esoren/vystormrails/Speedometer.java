package at.esoren.vystormrails;

import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.track.Track;
import org.bukkit.Location;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/**
 * The action-bar speedometer and the quiet/paused flags it honours. Split out of {@link RailsPlugin}; the state
 * stays there. Server thread (Folia: the rider's thread) only.
 */
final class Speedometer {
    private final RailsPlugin rails;

    Speedometer(RailsPlugin rails) { this.rails = rails; }

    void pauseSpeedometer(Player player) {
        if (rails.noticeUntil != null) rails.noticeUntil.put(player.getUniqueId(), System.currentTimeMillis() + 3500);
    }

    boolean quiet(Player player) {
        return player.getPersistentDataContainer() != null && player.getPersistentDataContainer().has(RailsPlugin.QUIET, PersistentDataType.BYTE);
    }

    void tickSpeedometer() {
        if (!rails.speedometer) return;
        for (Player player : rails.getServer().getOnlinePlayers())
            rails.work().cart(player, new RegionWork.Key("speedometer", player.getUniqueId()), () -> showSpeed(player), null);
    }

    /** The speedometer of one rider, on his thread. */
    private void showSpeed(Player player) {
        {
            if (!(player.getVehicle() instanceof Minecart cart) || rails.holds.containsKey(cart.getUniqueId())) return;
            if (player.getPersistentDataContainer().has(RailsPlugin.HIDE_SPEED, PersistentDataType.BYTE)
                    || rails.noticeUntil.getOrDefault(player.getUniqueId(), 0L) > System.currentTimeMillis()) return;
            double speed = cart.getVelocity().length();
            if (speed < 0.02) return;
            String dest = rails.destination(cart), kmh = Integer.toString(Track.kmh(speed)), max = Integer.toString(Track.kmh(cart.getMaxSpeed()));
            Location at = cart.getLocation();
            Network.Station target = null;
            if (dest != null) {
                Network directory = rails.network(cart.getWorld());
                Long pinned = new Destinations(rails).selectedPlatform(cart, dest);
                target = pinned == null ? directory.nearest(dest, at.getBlockX(), at.getBlockZ()) : directory.stationAt(pinned);
            }
            rails.core.compat().platform().sendActionBar(player, dest == null ? rails.lang.component(player, "speedometer", "kmh", kmh, "max", max)
                    : target == null ? rails.lang.component(player, "speedometer-dest", "kmh", kmh, "max", max, "dest", dest)
                    : rails.lang.component(player, "speedometer-dest-distance", "kmh", kmh, "max", max, "dest", dest,
                            "distance", Integer.toString(Network.distance(target, at.getBlockX(), at.getBlockZ()))));
        }
    }
}
