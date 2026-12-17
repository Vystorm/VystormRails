package at.esoren.vystormrails;

import at.esoren.vystormrails.lines.LineChunks;
import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.network.Platforms;
import at.esoren.vystormrails.network.RailClock;
import at.esoren.vystormrails.track.Track;
import static at.esoren.vystormrails.RailsFlags.Key.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;

/**
 * Carts held at stations and freight stops: waiting, free platforms, departure, and the chunk tickets of line
 * carts. Split out of {@link RailsPlugin}; the state stays there. Each method says on which thread it runs.
 * Internal, not API.
 */
public final class StationHolds {
    private final RailsPlugin rails;

    /** Internal, not API. */
    public StationHolds(RailsPlugin rails) { this.rails = rails; }

    private void launch(Minecart cart, BlockFace direction, double speed) {
        if (direction == null) return;
        double value = Double.isNaN(speed) || speed <= 0 ? Math.max(cart.getMaxSpeed(), rails.defaultSpeed) : Math.min(speed, rails.cap);
        if (!Double.isNaN(speed) && speed > 0) cart.setMaxSpeed(Math.max(cart.getMaxSpeed(), value));
        cart.setVelocity(direction.getDirection().multiply(value));
    }

    void saveWait(Minecart cart, RailsPlugin.Hold hold) {
        if (hold.direction() == null) return;
        cart.getPersistentDataContainer().set(RailsPlugin.WAIT, PersistentDataType.STRING,
                hold.until() + "|" + hold.direction() + "|" + hold.speed() + "|" + (hold.station() == null ? "" : hold.station()));
    }

    void restoreWait(Minecart cart) {
        var data = cart.getPersistentDataContainer();
        String saved = data.get(RailsPlugin.WAIT, PersistentDataType.STRING);
        if (saved == null) return;
        try {
            String[] fields = saved.split("\\|", 4);
            RailsPlugin.Hold hold = new RailsPlugin.Hold(Long.parseLong(fields[0]), BlockFace.valueOf(fields[1]), Double.parseDouble(fields[2]),
                    fields[3].isEmpty() ? null : fields[3]);
            if (hold.until() < 0 || !Track.horizontal(hold.direction()) || !Double.isFinite(hold.speed()) || hold.speed() <= 0)
                throw new IllegalArgumentException();
            rails.holds.put(cart.getUniqueId(), hold);
        } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) { data.remove(RailsPlugin.WAIT); }
    }

    /**
     * Every tick: each held cart counts down on its own thread (1.27.0, Folia); on Paper, Purpur and Spigot at once,
     * one cart after the other as before.
     */
    void tickHolds() {
        if (rails.holds.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (UUID id : List.copyOf(rails.holds.keySet())) {
            Entity entity = rails.getServer().getEntity(id);
            if (!(entity instanceof Minecart cart) || !cart.isValid()) { rails.holds.remove(id); forgetHeld(id); continue; }
            rails.work().cart(cart, new RegionWork.Key("hold", id), () -> tickHold(cart, now), () -> { rails.holds.remove(id); forgetHeld(id); });
        }
        if (rails.platformWaits != null && !rails.platformWaits.isEmpty()) rails.platformWaits.keySet().retainAll(rails.holds.keySet());
        if (rails.heldAt != null && !rails.heldAt.isEmpty()) rails.heldAt.keySet().retainAll(rails.holds.keySet());
    }

    private void forgetHeld(UUID id) { if (rails.heldAt != null) rails.heldAt.remove(id); }

    /** One tick of one held cart, on the cart's thread. */
    private void tickHold(Minecart cart, long now) {
        UUID id = cart.getUniqueId();
        RailsPlugin.Hold hold = rails.holds.get(id);
        if (hold == null) return;
        if (!cart.isValid()) { rails.holds.remove(id); forgetHeld(id); return; }
        if (rails.heldAt != null) rails.heldAt.put(id, RailsPlugin.standingAt(cart.getLocation()));
        if (rails.signsOff && TrainLines.assigned(cart)) { cart.setVelocity(new Vector()); return; }
        if (now < hold.until()) {
            cart.setVelocity(new Vector());
            long left = (hold.until() - now + 999) / 1000;
            if (now / 50 % 20 == 0)
                for (Entity rider : new Destinations(rails).trainPassengers(cart))
                    if (rider instanceof Player player) rails.core.compat().platform().sendActionBar(player, left >= 180
                            ? rails.lang.component(player, "rail-time", "time", RailClock.clockTime(hold.until()), "wait", rails.waitText(player, left))
                            : rails.lang.component(player, "station-countdown", "seconds", Long.toString(left)));
            return;
        }
        if (hold.station() != null && platformTaken(cart, now)) { cart.setVelocity(new Vector()); return; }
        rails.holds.remove(id);
        forgetHeld(id);
        if (rails.platformWaits != null) rails.platformWaits.remove(id);
        cart.getPersistentDataContainer().remove(RailsPlugin.WAIT);
        if (!Track.horizontal(hold.direction()) || (rails.activeLines() != null && !rails.activeLines().depart(cart))) return;
        if (hold.station() != null)
            for (Minecart member : new Destinations(rails).trainCars(cart)) new FareDesk(rails).chargeFares(member, hold.station());
        launch(cart, hold.direction(), hold.speed());
        announceNextStop(cart);
        for (Entity rider : new Destinations(rails).trainPassengers(cart))
            if (rider instanceof Player player && !new Speedometer(rails).quiet(player)) player.playSound(player.getLocation(), Sound.ENTITY_MINECART_RIDING, 0.4f, 1.4f);
    }

    /**
     * Free platforms (1.27.0): true while another cart still stands at the station this cart heads for next (its line's
     * next stop or its destination). The riders see why in the action bar; after stations.max-platform-wait-seconds the
     * cart leaves anyway.
     */
    private boolean platformTaken(Minecart cart, long now) {
        if (!rails.waitForPlatform || rails.platformWaits == null || rails.holds.size() < 2 || !rails.flags.allowed(RAIL_SIGNS, cart.getLocation())) return false;
        String dest = rails.destination(cart);
        if (dest == null) return false;
        Location at = cart.getLocation();
        Network directory = rails.network(cart.getWorld());
        Long pinned = new Destinations(rails).selectedPlatform(cart, dest);
        Network.Station target = pinned == null ? directory.nearest(dest, at.getBlockX(), at.getBlockZ()) : directory.stationAt(pinned);
        if (target == null) return false;
        long platform = Network.pack(target.x(), target.y(), target.z());
        Map<UUID, Long> standing = new HashMap<>(), heading = new HashMap<>();
        for (UUID id : rails.holds.keySet()) {
            Entity held = rails.getServer().getEntity(id);
            if (!(held instanceof Minecart) || !held.isValid()) continue;
            if (rails.work().mine(held)) { if (held.getWorld().equals(cart.getWorld())) standing.put(id, RailsPlugin.standingAt(held.getLocation())); }
            else if (rails.heldAt != null && rails.heldAt.get(id) instanceof Long rail && cart.getWorld().equals(held.getWorld())) standing.put(id, rail); // Folia: another region
        }
        rails.platformWaits.forEach((id, wait) -> heading.put(id, wait[0]));
        long[] wait = rails.platformWaits.get(cart.getUniqueId());
        if (wait == null || wait[0] != platform) wait = new long[] {platform, now};
        java.util.Set<UUID> train = new java.util.HashSet<>();
        for (Minecart member : new Destinations(rails).trainCars(cart)) train.add(member.getUniqueId());
        if (!Platforms.mustWait(cart.getUniqueId(), platform, standing, heading, train, now - wait[1], rails.platformWaitMillis)) return false;
        rails.platformWaits.put(cart.getUniqueId(), wait);
        if (now / 50 % 20 == 0)
            for (Entity rider : new Destinations(rails).trainPassengers(cart))
                if (rider instanceof Player player) {
                    new Speedometer(rails).pauseSpeedometer(player);
                    rails.core.compat().platform().sendActionBar(player, rails.lang.component(player, "platform-taken", "station", target.name()));
                }
        return true;
    }

    /**
     * 1.27.0: every second the chunks of the carts on scheduled lines get plugin chunk tickets, so a line runs on while
     * nobody is near; with lines or keep-chunks-loaded switched off every ticket goes and nothing is loaded at the next start.
     */
    void tickLineChunks() {
        if (rails.lineChunks == null) return;
        TrainLines active = rails.activeLines();
        if (active == null || !rails.keepLineChunks) {
            if (rails.lineChunks.held() > 0) rails.lineChunks.release();
            java.util.Set<LineChunks.Spot> none = rails.lineChunks.clearSaved();
            if (none != null) { byte[] bytes = LineChunks.encode(none); rails.tasks.async(() -> rails.lineChunks.write(bytes)); }
            return;
        }
        List<Minecart> running = new ArrayList<>(active.candidates());
        running.sort(java.util.Comparator.comparing(Minecart::getUniqueId));
        // Each line cart reports where its train is on its own thread (Folia); the tickets move on the global thread
        // once every report is in. On Paper, Purpur and Spigot all of it runs at once, in this tick.
        java.util.concurrent.atomic.AtomicInteger open = new java.util.concurrent.atomic.AtomicInteger(running.size() + 1);
        Runnable reported = () -> { if (open.decrementAndGet() == 0) rails.work().global(() -> moveLineChunks(running)); };
        for (Minecart cart : running) {
            UUID id = cart.getUniqueId();
            boolean handed = rails.work().cart(cart, new RegionWork.Key("line", id), () -> {
                try { reportLineCart(active, cart); } finally { reported.run(); }
            }, () -> { rails.lineReports.remove(id); reported.run(); });
            if (!handed) reported.run(); // its last report is still on the way: the one before counts
        }
        reported.run();
    }

    /** On the cart's thread: its train's cars as {@link LineChunks.Car}s, or nothing when it left its line. */
    private void reportLineCart(TrainLines active, Minecart cart) {
        if (!cart.isValid() || !active.bound(cart)) { rails.lineReports.remove(cart.getUniqueId()); return; }
        List<UUID> ids = new ArrayList<>();
        List<LineChunks.Car> train = new ArrayList<>();
        for (Minecart member : new Destinations(rails).trainCars(cart)) {
            ids.add(member.getUniqueId());
            Location at = member.getLocation();
            Vector velocity = member.getVelocity();
            RailsPlugin.Hold hold = rails.holds.get(member.getUniqueId());
            if (velocity.lengthSquared() < 1.0E-4 && hold != null && hold.direction() != null) velocity = hold.direction().getDirection();
            train.add(new LineChunks.Car(member.getWorld().getUID(), at.getX(), at.getZ(), velocity.getX(), velocity.getZ()));
        }
        rails.lineReports.put(cart.getUniqueId(), new RailsPlugin.LineReport(ids, train));
    }

    /** On the global thread: the tickets follow the reported trains, served in the order of their carts' ids. */
    private void moveLineChunks(List<Minecart> running) {
        if (rails.lineChunks == null) return;
        List<List<LineChunks.Car>> carts = new ArrayList<>();
        java.util.Set<UUID> seen = new java.util.HashSet<>(), listed = new java.util.HashSet<>();
        for (Minecart cart : running) {
            UUID id = cart.getUniqueId();
            listed.add(id);
            RailsPlugin.LineReport report = rails.lineReports.get(id);
            if (report == null || !seen.add(id)) continue;
            seen.addAll(report.cars());
            carts.add(report.positions());
        }
        rails.lineReports.keySet().retainAll(listed);
        java.util.Set<LineChunks.Spot> save = rails.lineChunks.update(LineChunks.wanted(carts, rails.maxKeptCarts), System.currentTimeMillis());
        if (save != null) { byte[] bytes = LineChunks.encode(save); rails.tasks.async(() -> rails.lineChunks.write(bytes)); }
    }

    /** 1.27.0: riders of a cart on a scheduled line see its next stop in the action bar when it leaves a station. */
    private void announceNextStop(Minecart cart) {
        if (!rails.announceNextStop || !new Destinations(rails).scheduledTrain(cart)) return;
        String next = rails.destination(cart);
        if (next == null || next.isBlank()) return;
        for (Entity rider : new Destinations(rails).trainPassengers(cart))
            if (rider instanceof Player player) {
                new Speedometer(rails).pauseSpeedometer(player);
                rails.core.compat().platform().sendActionBar(player, rails.lang.component(player, "next-stop", "station", next));
            }
    }
}
