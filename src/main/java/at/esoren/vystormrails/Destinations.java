package at.esoren.vystormrails;

import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.network.StationNames;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Destinations and platforms of players, carts and trains, and the cars of a train. Split out of
 * {@link RailsPlugin}; the state stays there. Server thread (Folia: the owning thread of the cart or player) only.
 */
final class Destinations {
    private final RailsPlugin rails;

    Destinations(RailsPlugin rails) { this.rails = rails; }

    static NamespacedKey platformKey(Player player) { return new NamespacedKey("vystormrails", "platform/" + player.getWorld().getUID()); }

    void pin(Player player, Network.Station stop) {
        if (rails.destinationsOff || !rails.stationStillThere(player.getWorld(), stop)) return;
        player.getPersistentDataContainer().set(platformKey(player), PersistentDataType.LONG, stop.key());
        if (player.getVehicle() instanceof Minecart cart && !scheduledTrain(cart))
            pinCart(cart, stop.key());
    }

    static void pinCart(Minecart cart, long coordinate) {
        cart.getPersistentDataContainer().set(RailsPlugin.PLATFORM_WORLD, PersistentDataType.STRING, cart.getWorld().getUID().toString());
        cart.getPersistentDataContainer().set(RailsPlugin.PLATFORM, PersistentDataType.LONG, coordinate);
    }

    private static boolean platformWorldMatches(Minecart cart) {
        String world = cart.getPersistentDataContainer().get(RailsPlugin.PLATFORM_WORLD, PersistentDataType.STRING);
        return world == null || world.equals(cart.getWorld().getUID().toString());
    }

    private NamespacedKey personalKey(Player player) {
        return new NamespacedKey(rails.owner, "dest_" + player.getWorld().getUID());
    }

    String destination(Player player) {
        if (rails.destinationsOff) return null;
        var data = player.getPersistentDataContainer();
        var key = personalKey(player);
        String legacy = data.get(rails.destKey, PersistentDataType.STRING);
        if (legacy != null) {
            if (!data.has(key, PersistentDataType.STRING)) data.set(key, PersistentDataType.STRING, legacy);
            data.remove(rails.destKey);
        }
        return data.get(key, PersistentDataType.STRING);
    }

    /** Sets or (null) clears the player's destination and that of the cart they ride. */
    void setDestination(Player player, String dest) {
        if (rails.off(player, RailSwitches.DESTINATIONS)) return;
        new Speedometer(rails).pauseSpeedometer(player);
        Minecart cart = player.getVehicle() instanceof Minecart riding ? riding : null;
        player.getPersistentDataContainer().remove(platformKey(player));
        if (cart != null && !scheduledTrain(cart)) rails.cartDestination(cart, dest);
        player.getPersistentDataContainer().remove(rails.destKey);
        if (dest == null) {
            player.getPersistentDataContainer().remove(personalKey(player));
            rails.lang.send(player, "dest-cleared");
            return;
        }
        player.getPersistentDataContainer().set(personalKey(player), PersistentDataType.STRING, dest);
        rails.lang.send(player, "dest-set", "dest", dest);
    }

    boolean scheduledTrain(Minecart cart) {
        if (scheduled(cart)) return true;
        if (rails.trains == null || !rails.trains.coupled(cart.getUniqueId())) return false;
        return trainCars(cart).stream().anyMatch(this::scheduled);
    }

    boolean scheduled(Minecart cart) {
        return (rails.lines != null ? rails.lines.bound(cart) : TrainLines.assigned(cart)) || TrainLines.suspended(cart);
    }

    /** The cart's destination, else that of a rider; in a train the first one found along the train. */
    String destination(Minecart cart) {
        if (rails.destinationsOff) return null;   // destinations.enabled false (1.21.0): carts ride without a destination
        if (rails.trains != null && rails.trains.coupled(cart.getUniqueId())) {
            for (Minecart member : trainCars(cart)) if (scheduled(member))
                return member.getPersistentDataContainer().get(rails.destKey, PersistentDataType.STRING);
        }
        String dest = ownDestination(cart);
        if (dest == null && rails.trains.coupled(cart.getUniqueId()))
            for (UUID id : rails.trains.train(cart.getUniqueId()))
                if (!id.equals(cart.getUniqueId()) && rails.getServer().getEntity(id) instanceof Minecart other && rails.work().mine(other) && (dest = ownDestination(other)) != null) break;
        return dest;
    }

    List<Minecart> trainCars(Minecart cart) {
        if (rails.trains == null || !rails.trains.coupled(cart.getUniqueId())) return List.of(cart);
        List<Minecart> cars = new ArrayList<>();
        for (UUID id : rails.trains.train(cart.getUniqueId())) {
            if (id.equals(cart.getUniqueId())) cars.add(cart);
            else if (rails.getServer().getEntity(id) instanceof Minecart member && rails.work().mine(member)) cars.add(member);
        }
        return cars;
    }

    List<Entity> trainPassengers(Minecart cart) {
        return trainCars(cart).stream().flatMap(member -> member.getPassengers().stream()).toList();
    }

    Long selectedPlatform(Minecart cart, String name) {
        for (Minecart member : trainCars(cart)) {
            var data = member.getPersistentDataContainer();
            if (data == null || !StationNames.arrived(name, data.get(rails.destKey, PersistentDataType.STRING)) || !platformWorldMatches(member)) continue;
            return data.get(RailsPlugin.PLATFORM, PersistentDataType.LONG);
        }
        return null;
    }

    static boolean matchesPlatform(PersistentDataContainer data, NamespacedKey key, long platform) {
        Long target = data == null ? null : data.get(key, PersistentDataType.LONG);
        return target == null || target == platform;
    }

    void clearDestination(Minecart cart, String station, long platform) {
        for (Minecart member : trainCars(cart)) {
            var data = member.getPersistentDataContainer();
            if (platformWorldMatches(member) && StationNames.arrived(station, data.get(rails.destKey, PersistentDataType.STRING)) && matchesPlatform(data, RailsPlugin.PLATFORM, platform)) rails.cartDestination(member, null);
            for (Entity rider : member.getPassengers())
                if (rider instanceof Player player && StationNames.arrived(station, rails.destination(player)) && matchesPlatform(player.getPersistentDataContainer(), platformKey(player), platform)) {
                    player.getPersistentDataContainer().remove(personalKey(player));
                    player.getPersistentDataContainer().remove(platformKey(player));
                }
        }
    }

    private String ownDestination(Minecart cart) {
        String dest = platformWorldMatches(cart) ? cart.getPersistentDataContainer().get(rails.destKey, PersistentDataType.STRING) : null;
        if (dest == null)
            for (Entity rider : cart.getPassengers())
                if (rider instanceof Player player) dest = rails.destination(player);
        return dest;
    }
}
