package at.esoren.vystormrails;

import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.network.RailClock;
import at.esoren.vystormrails.network.StationNames;
import at.esoren.vystormrails.signs.Freight;
import at.esoren.vystormrails.signs.RailSign;
import at.esoren.vystormrails.track.Router;
import at.esoren.vystormrails.track.Track;
import at.esoren.vystormrails.track.TrackLookup;
import static at.esoren.vystormrails.RailsFlags.Key.*;
import static at.esoren.vystormrails.track.Track.isRail;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Rail;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.RideableMinecart;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;

/**
 * What a cart does when it enters a new block: signs act, switches and auto-routing set junctions, freight
 * stops load and unload. Split out of {@link RailsPlugin}; the state stays there. Server thread (Folia: the cart's
 * region thread) only.
 */
final class CartRouting {
    private final RailsPlugin rails;

    CartRouting(RailsPlugin rails) { this.rails = rails; }

    /** One cart step (VehicleMoveEvent, MONITOR): network survey, signs, switches and the top speed of the block. */
    void move(VehicleMoveEvent event) {
        if (!(event.getVehicle() instanceof Minecart cart)) return;
        rails.countRide(cart, event.getFrom(), event.getTo());
        if (rails.cartBlocks.busy(cart.getUniqueId())) return;
        Location from = event.getFrom(), to = event.getTo();
        if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) return;
        Block rail = TrackLookup.railAt(rails.work(), to.getBlock());
        if (rail == null) return;
        rails.network(rail.getWorld()).add(rail.getX(), rail.getZ());
        Vector velocity = cart.getVelocity();
        BlockFace heading = Track.heading(velocity.getX(), velocity.getZ());
        if (heading == null) heading = Track.heading(to.getX() - from.getX(), to.getZ() - from.getZ());

        // Coupled carts behind the front of a train only follow: no stations, no switches of their own.
        if (rails.trains.trailing(cart.getUniqueId())) {
            for (RailSign sign : new RailSigns(rails).actingSigns(rail)) if (sign.kind() == RailSign.Kind.SPEED || sign.kind() == RailSign.Kind.DEST || sign.kind() == RailSign.Kind.FREIGHT) act(cart, rail, sign, heading);
            return;
        }
        // A switch one block ahead is set before the cart gets there.
        if (heading != null) {
            Block ahead = TrackLookup.railAt(rails.work(), rail.getRelative(heading));
            if (ahead != null) route(cart, ahead, heading);
        }
        for (RailSign sign : new RailSigns(rails).actingSigns(rail)) act(cart, rail, sign, heading);
        if (heading != null) route(cart, rail, heading);
        cart.setMaxSpeed(rails.maxSpeed(cart, rail, heading));
    }

    private void route(Minecart cart, Block rail, BlockFace heading) {
        if (rail.getType() != Material.RAIL || !(rail.getBlockData() instanceof Rail data)) return;
        BlockFace exit = null;
        boolean signed = false;
        for (RailSign sign : new RailSigns(rails).actingSigns(rail)) {
            if (sign.kind() != RailSign.Kind.SWITCH) continue;
            exit = sign.route(rails.destination(cart));
            if (exit != null && !rails.flags.allowed(RAIL_ROUTING, rail.getLocation())) return;
            signed = true;
            break;
        }
        if (!signed) exit = autoRoute(cart, rail, heading);
        Rail.Shape shape = exit == null ? null : Track.junction(heading, exit);
        if (shape != null && data.getShapes().contains(shape) && data.getShape() != shape) {
            data.setShape(shape);
            rail.setBlockData(data, false);
        }
    }

    /** Auto-routing: at a junction without switch sign, the way towards the cart's destination station; null otherwise. */
    BlockFace autoRoute(Minecart cart, Block rail, BlockFace heading) {
        if (!rails.routing) return null;
        String dest = rails.destination(cart);
        if (dest == null || dest.isBlank() || !rails.flags.allowed(RAIL_ROUTING, rail.getLocation())) return null;
        World world = rail.getWorld();
        Long platform = new Destinations(rails).selectedPlatform(cart, dest);
        String key = String.valueOf(platform) + ":" + rails.core.compat().platform().getBlockKey(rail) + ":" + heading + ":" + dest.toLowerCase(Locale.ROOT);
        long revision = rails.network(world).revision();
        Optional<BlockFace> cached = rails.routes.get(world.getUID(), revision, key);
        if (cached != null) {
            routeNotice(cart, dest, rails.routes.notice(world.getUID(), key));
            return cached.orElse(null);
        }
        String notice = null;
        Router.Grid grid = new WorldGrid(world, rails.work());
        BlockFace exit = null;
        if (Router.junction(grid, rail.getX(), rail.getY(), rail.getZ())) {
            List<Router.Target> targets = new ArrayList<>();
            for (Network.Station station : rails.network(world).stations())
                if ((platform == null || platform == station.key()) && station.name().equalsIgnoreCase(dest)) targets.add(new Router.Target(station.x(), station.y(), station.z()));
            Router.Turn turn = Router.search(grid, rail.getX(), rail.getY(), rail.getZ(), heading, targets, rails.routingLimit);
            exit = turn.exit();
            notice = exit == null ? "rail-route-missing" : turn.estimated() ? "rail-route-estimated" : "confirmed";
            routeNotice(cart, dest, notice);
        }
        rails.routes.put(world.getUID(), revision, key, exit, notice);
        return exit;
    }

    private static final NamespacedKey ROUTE_NOTICE = new NamespacedKey("vystormrails", "route_notice");

    private void routeNotice(Minecart cart, String destination, String notice) {
        if (notice == null) return;
        var data = cart.getPersistentDataContainer();
        if (notice.equals("confirmed")) { data.remove(ROUTE_NOTICE); return; }
        String state = notice + "/" + destination;
        if (state.equals(data.get(ROUTE_NOTICE, PersistentDataType.STRING))) return;
        data.set(ROUTE_NOTICE, PersistentDataType.STRING, state);
        for (Entity rider : new Destinations(rails).trainPassengers(cart)) if (rider instanceof Player player) rails.lang.send(player, notice, "dest", destination);
    }

    /** The loaded world for the router; never loads chunks. */
    private record WorldGrid(World world, RegionWork work) implements Router.Grid {
        @Override public boolean loaded(int x, int z) { return work.mine(world, x >> 4, z >> 4) && world.isChunkLoaded(x >> 4, z >> 4); }

        @Override public Rail.Shape rail(int x, int y, int z) {
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) return null;
            Block block = world.getBlockAt(x, y, z);
            return isRail(block.getType()) && block.getBlockData() instanceof Rail data ? data.getShape() : null;
        }

        @Override public boolean plain(int x, int y, int z) {
            return y >= world.getMinHeight() && y < world.getMaxHeight() && world.getBlockAt(x, y, z).getType() == Material.RAIL;
        }
    }

    void act(Minecart cart, Block rail, RailSign sign, BlockFace heading) {
        PersistentDataContainer data = cart.getPersistentDataContainer();
        switch (sign.kind()) {
            case SPEED -> {
                if (sign.speed() <= 0) data.remove(rails.speedKey);
                else data.set(rails.speedKey, PersistentDataType.DOUBLE, Math.min(sign.speed(), rails.cap));
            }
            case DEST -> {
                if (rails.destinationsOff || new Destinations(rails).scheduledTrain(cart)) return;
                rails.cartDestination(cart, sign.text());
                for (Entity rider : cart.getPassengers())
                    if (rider instanceof Player player) {
                        new Speedometer(rails).pauseSpeedometer(player);
                        rails.core.compat().platform().sendActionBar(player, rails.lang.component(player, "dest-set", "dest", sign.text()));
                    }
            }
            case COLLECT -> {
                if (!new Destinations(rails).scheduled(cart) && cart instanceof RideableMinecart && cart.getPassengers().isEmpty() && !rails.trains.coupled(cart.getUniqueId())) new CartReturns(rails).collect(cart);
            }
            case STATION -> {
                rails.network(rail.getWorld()).station(new Network.Station(sign.text(), rail.getX(), rail.getY(), rail.getZ()));
                if (rails.holds.containsKey(cart.getUniqueId())) return;
                BlockFace onwards = sign.direction() != null ? sign.direction() : heading;
                double speed = Math.max(cart.getVelocity().length(), Math.max(rails.defaultSpeed, 0.2));
                cart.setVelocity(new Vector());
                Location center = rail.getLocation().add(0.5, cart.getLocation().getY() - rail.getY(), 0.5);
                center.setYaw(cart.getLocation().getYaw());
                rails.core.compat().passengers().teleportRetainingPassengers(cart, center);
                long platform = Network.pack(rail.getX(), rail.getY(), rail.getZ());
                String destination = rails.destination(cart);
                Long selected = new Destinations(rails).selectedPlatform(cart, destination);
                boolean arrived = StationNames.arrived(sign.text(), destination) && (selected == null || selected == platform);
                long until = System.currentTimeMillis() + sign.seconds() * 1000L;
                TrainLines active = rails.activeLines();
                boolean scheduled = active != null && active.bound(cart);
                long departure = active == null ? -1 : active.arrive(cart, sign.text(), until, onwards, speed);
                if (departure == 0) return;
                RailsPlugin.Hold hold = new RailsPlugin.Hold(departure > 0 ? departure : until, onwards, speed, sign.text());
                rails.holds.put(cart.getUniqueId(), hold);
                if (departure < 0) new StationHolds(rails).saveWait(cart, hold);
                long waitSeconds = Math.max(0, ((departure > 0 ? departure : until) - System.currentTimeMillis() + 999) / 1000);
                for (Entity rider : new Destinations(rails).trainPassengers(cart))
                    if (rider instanceof Player player) {
                        new FareDesk(rails).previewFare(player, player.getVehicle() instanceof Minecart seat ? seat : cart, sign.text(), hold.until());
                        String name = sign.text().isBlank() ? rails.lang.plain(player, "station-unnamed") : sign.text();
                        rails.core.compat().platform().sendActionBar(player, waitSeconds >= 180
                                ? rails.lang.component(player, "rail-arrival-time", "station", name, "time", RailClock.clockTime(hold.until()), "wait", rails.waitText(player, waitSeconds))
                                : rails.lang.component(player, "station-arrive", "station", name, "seconds", Long.toString(waitSeconds)));
                        boolean reached = arrived;
                        if (!scheduled) {
                            String personal = rails.destination(player);
                            if (personal != null) reached = StationNames.arrived(sign.text(), personal)
                                    && Destinations.matchesPlatform(player.getPersistentDataContainer(), Destinations.platformKey(player), platform);
                        }
                        if (!new Speedometer(rails).quiet(player) && !(reached && rails.arrivalTitle)) player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, 1.2f);
                        if (reached && rails.arrivalTitle) {
                            rails.core.compat().platform().showTitle(player, net.kyori.adventure.title.Title.title(rails.lang.component(player, "arrival-title", "station", name),
                                    rails.lang.component(player, rails.arrivalClear && !scheduled ? "arrival-subtitle-cleared" : "arrival-subtitle", "station", name)));
                            if (!new Speedometer(rails).quiet(player)) player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 1.0f);
                        }
                    }
                if (rails.arrivalClear && !scheduled) new Destinations(rails).clearDestination(cart, sign.text(), platform);
            }
            case FREIGHT -> {
                if (!(cart instanceof org.bukkit.inventory.InventoryHolder holder) || rails.holds.containsKey(cart.getUniqueId()) || !rails.freightEnabled()
                        || !rails.flags.allowed(FREIGHT, rail.getLocation())) return;
                org.bukkit.inventory.Inventory container = freightContainer(rail, sign.direction());
                if (container == null) return;
                int limit = Math.clamp(rails.getConfig().getInt("freight.items-per-stop", 256), 1, 3456);
                int moved = switch (sign.text()) {
                    case "load" -> Freight.move(container, holder.getInventory(), limit);
                    case "unload" -> Freight.move(holder.getInventory(), container, limit);
                    default -> Freight.exchange(holder.getInventory(), container, limit);
                };
                rails.freightMoved += moved;
                double speed = Math.max(cart.getVelocity().length(), Math.max(rails.defaultSpeed, 0.2));
                if (moved > 0 && sign.seconds() > 0) {
                    cart.setVelocity(new Vector());
                    RailsPlugin.Hold hold = new RailsPlugin.Hold(System.currentTimeMillis() + sign.seconds() * 1000L, heading, speed);
                    rails.holds.put(cart.getUniqueId(), hold);
                    new StationHolds(rails).saveWait(cart, hold);
                }
            }
            case SWITCH -> { }
        }
    }

    /** The nearest chest, barrel, hopper or other container next to the rail or its support block, or null. */
    org.bukkit.inventory.Inventory freightContainer(Block rail, BlockFace selected) {
        Block support = rail.getRelative(BlockFace.DOWN);
        for (Block base : new Block[] {rail, support})
            for (BlockFace face : new BlockFace[] {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.DOWN}) {
                if (selected != null && face != selected) continue;
                Block near = base.getRelative(face);
                if (!TrackLookup.loaded(rails.work(), near)) continue;
                if (rails.core.compat().platform().getState(near, false) instanceof org.bukkit.block.Container container) return container.getInventory();
            }
        return null;
    }
}
