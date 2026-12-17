package at.esoren.vystormrails.blocks;

import at.esoren.vystormrails.compat.CartCompat;
import at.esoren.vystormrails.RailsFlags;
import at.esoren.vystormrails.RegionWork;
import at.esoren.vystormrails.track.Track;
import at.esoren.vystormrails.track.TrackLookup;
import at.esoren.vystormrails.trains.Trains;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Rail;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.util.Vector;

/**
 * What blocks do to carts besides speed:
 * <ul>
 *   <li>ground blocks off the track: ice slides (rider steers with A/D, brakes with S), honey catches a cart</li>
 *   <li>jump: the last rail on a slime block throws the cart into the air</li>
 *   <li>bounce: a slime block behind the end of the track sends the cart back</li>
 *   <li>shift: a slime block beside the rail moves the cart onto the parallel track on the other side</li>
 *   <li>spin: a rail on magma spins the cart once and sends it back</li>
 *   <li>elevator: a column of scaffolding at the end of the track lifts or lowers the cart to the track at its other end</li>
 *   <li>float: on lava the cart swims like a boat (W/A/S/D), rider and cart do not burn</li>
 *   <li>signal: a rail on the signal block holds carts while the block is powered or a cart is on the track ahead</li>
 * </ul>
 * Vanilla off-track physics (0.5 on the ground, 0.95 in the air) is restored once the cart is back on normal ground or
 * on rails.
 * Server thread (Folia: each cart's region thread, through {@link at.esoren.vystormrails.RegionWork}).
 * Internal, not API.
 */
public final class CartBlocks implements Listener {
    final Vystorm.vystorm_core.compat.CompatInterface compat;
    final CartCompat.Controls controls;
    final RailsFlags flags;

    /** Internal, not API. @param compat Core's compatibility manager, {@code api.compat()} */
    public CartBlocks(Vystorm.vystorm_core.compat.CompatInterface compat) {
        this(compat, RailsFlags.NONE);
    }

    /** Internal, not API. */
    public CartBlocks(Vystorm.vystorm_core.compat.CompatInterface compat, RailsFlags flags) {
        this.flags = flags;
        this.compat = compat;
        this.controls = CartCompat.controls(compat.server(), Player.class);
    }

    final CartCompat.Fire fire = CartCompat.fire(Entity.class);

    /** Internal, not API. */
    public void reportCompatibility(Logger logger) {
        if (!CartCompat.hasMethod(Player.class, "getCurrentInput"))
            logger.info("Player input API unavailable: W/A/S/D cart steering disabled; ice sliding and lava floating remain enabled.");
        if (!CartCompat.hasMethod(Entity.class, "setVisualFire", net.kyori.adventure.util.TriState.class))
            logger.info("TriState visual fire API unavailable: lava carts retain vanilla flames (visual-fire: false has no effect); heat protection remains enabled.");
    }
    static final Vector GROUND = new Vector(0.5, 0.5, 0.5), AIR = new Vector(0.95, 0.95, 0.95);
    static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
    static final Set<EntityDamageEvent.DamageCause> HEAT = EnumSet.of(EntityDamageEvent.DamageCause.LAVA,
            EntityDamageEvent.DamageCause.FIRE, EntityDamageEvent.DamageCause.FIRE_TICK, EntityDamageEvent.DamageCause.HOT_FLOOR);

    record Spin(int ticksLeft, BlockFace onwards, double speed) {}
    record Lift(int x, int z, double targetY, double step, Location exit, BlockFace onwards, double speed) {}
    record Signal(Block rail, BlockFace onwards, double speed, int waited, String reason) {}

    /** Swapped as a whole by load() (1.27.0): carts on other region threads never see them half filled. */
    volatile Map<Material, Double> ground = new EnumMap<>(Material.class);
    volatile Set<Material> floatOn = EnumSet.noneOf(Material.class);
    final Set<UUID> changed = java.util.concurrent.ConcurrentHashMap.newKeySet(), floating = java.util.concurrent.ConcurrentHashMap.newKeySet();
    final Map<UUID, Spin> spins = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, Lift> lifts = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, Signal> signals = new java.util.concurrent.ConcurrentHashMap<>();
    /** Hands each cart's tick to the thread that owns it (Folia); at once elsewhere and in tests. */
    RegionWork work = RegionWork.INLINE;
    /** Signals, elevators and spin blocks. */
    final CartStops stops = new CartStops(this);
    /** Sliding, floating and heat protection. */
    final CartFloat floats = new CartFloat(this);

    /** Internal, not API. */
    public void work(RegionWork work) { this.work = work == null ? RegionWork.INLINE : work; }
    BiConsumer<Player, String> notice = (player, key) -> { };
    Trains trains;
    Material jumpBlock, bounceBlock, shiftBlock, spinBlock, liftBlock, signalBlock;
    double jumpPower = 0.5, jumpFactor = 0.4, jumpMin = 0.2, airKeep = 0.99, bounceKeep = 0.8;
    double steerDegrees = 4, pushSpeed = 0.3, liftSpeed = 0.25, floatSpeed = 0.35;
    int shiftRange = 4, spinTicks = 20, liftHeight = 64, clearAhead = 8;
    boolean steer = true, spinReverse = true, visualFire = true;

    /** Action bar text for riders, by language key ("signal-red", "signal-occupied"). Internal, not API. */
    public void notices(BiConsumer<Player, String> notice) { this.notice = notice; }

    /** Coupled carts: signals ignore the own train, the other cart blocks leave trains alone. Internal, not API. */
    public void trains(Trains trains) { this.trains = trains; }

    /** Internal, not API. */
    public void load(ConfigurationSection config, Logger logger) { new CartBlockConfig(this).load(config, logger); }

    /** Internal, not API. */
    public boolean steeringAvailable() { return steer && CartCompat.hasMethod(Player.class, "getCurrentInput"); }
    /** Internal, not API. */
    public boolean reverses() { return spinReverse; }

    /** The cart blocks switched on, in order, as {language key, block names} for {@code /rails blocks}. Internal, not API. */
    public List<String[]> describe() { return new CartBlockConfig(this).describe(); }

    boolean permitted(Block block) { return flags.allowed(RailsFlags.Key.CART_BLOCKS, block.getLocation()); }

    /** True when this rail sits on an active jump block, so carts may leave it at full speed. Internal, not API. */
    public boolean launches(Block rail) {
        Block support = rail.getRelative(BlockFace.DOWN);
        return jumpBlock != null && support.getType() == jumpBlock && permitted(support);
    }

    /** True while the cart is spinning or riding an elevator; stations and speed logic leave it alone. Internal, not API. */
    public boolean busy(UUID cart) { return spins.containsKey(cart) || lifts.containsKey(cart) || signals.containsKey(cart); }

    // ---- entering blocks ------------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMove(VehicleMoveEvent event) {
        if (!(event.getVehicle() instanceof Minecart cart) || busy(cart.getUniqueId())) return;
        Location from = event.getFrom(), to = event.getTo();
        if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) return;
        Block rail = TrackLookup.railAt(work, to.getBlock());
        Vector velocity = cart.getVelocity();
        if (trains != null && trains.coupled(cart.getUniqueId())) {
            // Trains only obey signals (at the front); jump, bounce, shift, spin, elevator and float are for single carts.
            BlockFace heading = Track.heading(velocity.getX(), velocity.getZ());
            if (rail != null && heading != null && !trains.trailing(cart.getUniqueId())) stops.signal(cart, rail, heading, Math.hypot(velocity.getX(), velocity.getZ()));
            return;
        }
        if (rail != null) {
            if (changed.remove(cart.getUniqueId())) restore(cart);
            BlockFace heading = Track.heading(velocity.getX(), velocity.getZ());
            if (heading == null) heading = Track.heading(to.getX() - from.getX(), to.getZ() - from.getZ());
            if (heading != null) onRail(cart, rail, heading, velocity);
            return;
        }
        // Leaving the track over a jump block: up into the air, and far.
        Block left = TrackLookup.railAt(work, from.getBlock());
        double horizontal = Math.hypot(velocity.getX(), velocity.getZ());
        if (left != null && horizontal >= jumpMin && launches(left)) {
            cart.setVelocity(velocity.setY(Math.max(velocity.getY(), 0) + jumpPower + horizontal * jumpFactor));
            cart.setFlyingVelocityMod(new Vector(airKeep, 0.98, airKeep));
            changed.add(cart.getUniqueId());
            to.getWorld().playSound(to, Sound.BLOCK_SLIME_BLOCK_BREAK, 0.8f, 0.8f);
            return;
        }
        Block liquid = floats.floatBlock(to.getBlock());
        if (liquid != null && permitted(liquid)) {
            if (floating.add(cart.getUniqueId())) {
                cart.setGravity(false);
                cart.setMaxSpeed(Math.max(cart.getMaxSpeed(), floatSpeed * 2));
                if (!visualFire) fire.suppress(cart, true);
                to.getWorld().playSound(to, Sound.BLOCK_LAVA_EXTINGUISH, 0.5f, 1.4f);
            }
            return;
        }
        Block surface = floats.slideBlock(to.getBlock());
        Double keep = ground.get(surface.getType());
        if (keep != null && permitted(surface)) {
            cart.setDerailedVelocityMod(new Vector(keep, keep, keep));
            if (changed.add(cart.getUniqueId()) && keep >= 0.5 && !steeringAvailable()) stops.tellRiders(cart, "slide-passive");
        } else if (cart.isOnGround() && changed.remove(cart.getUniqueId())) {
            restore(cart);
        }
    }

    private void onRail(Minecart cart, Block rail, BlockFace heading, Vector velocity) {
        Block ahead = rail.getRelative(heading);
        boolean end = TrackLookup.loaded(work, ahead) && TrackLookup.railAt(work, ahead) == null && TrackLookup.railAt(work, ahead.getRelative(BlockFace.DOWN)) == null;
        double speed = Math.hypot(velocity.getX(), velocity.getZ());
        if (end && bounceBlock != null && ahead.getType() == bounceBlock && permitted(ahead)) {
            cart.setVelocity(velocity.multiply(-bounceKeep));
            rail.getWorld().playSound(rail.getLocation(), Sound.BLOCK_SLIME_BLOCK_FALL, 0.8f, 1.2f);
            return;
        }
        if (end && liftBlock != null && ahead.getType() == liftBlock && permitted(ahead) && stops.startLift(cart, rail, ahead, heading, speed)) return;
        if (stops.signal(cart, rail, heading, speed)) return;
        if (spinBlock != null && rail.getRelative(BlockFace.DOWN).getType() == spinBlock && permitted(rail.getRelative(BlockFace.DOWN))) {
            stops.hold(cart, rail);
            spins.put(cart.getUniqueId(), new Spin(spinTicks, spinReverse ? heading.getOppositeFace() : heading, Math.max(speed, 0.3)));
            rail.getWorld().playSound(rail.getLocation(), Sound.ENTITY_BLAZE_SHOOT, 0.4f, 1.6f);
            return;
        }
        if (shiftBlock != null) {
            for (BlockFace side : new BlockFace[] {left(heading), left(heading).getOppositeFace()}) {
                if (!TrackLookup.loaded(work, rail.getRelative(side)) || rail.getRelative(side).getType() != shiftBlock || !permitted(rail.getRelative(side))) continue;
                BlockFace away = side.getOppositeFace();
                for (int n = 1; n <= shiftRange; n++) {
                    Block target = rail.getRelative(away, n);
                    if (!TrackLookup.loaded(work, target)) break;
                    if (!Track.isRail(target.getType())) {
                        if (target.getType().isSolid()) break;
                        continue;
                    }
                    if (!(target.getBlockData() instanceof org.bukkit.block.data.Rail landing)
                            || !parallel(landing.getShape(), heading)) continue;
                    Location to = cart.getLocation().add(away.getModX() * n, 0, away.getModZ() * n);
                    compat.passengers().teleportRetainingPassengers(cart, to);
                    cart.setVelocity(velocity);
                    rail.getWorld().playSound(to, Sound.BLOCK_SLIME_BLOCK_PLACE, 0.8f, 1.4f);
                    rail.getWorld().spawnParticle(Particle.ITEM_SLIME, rail.getLocation().add(0.5, 0.3, 0.5), 8, 0.3, 0.1, 0.3);
                    return;
                }
            }
        }
    }

    /** Internal, not API. */
    public static boolean parallel(org.bukkit.block.data.Rail.Shape shape, BlockFace heading) {
        return switch (shape) {
            case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> heading == BlockFace.NORTH || heading == BlockFace.SOUTH;
            case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> heading == BlockFace.EAST || heading == BlockFace.WEST;
            default -> false;
        };
    }

    static BlockFace left(BlockFace heading) {
        return switch (heading) {
            case NORTH -> BlockFace.WEST;
            case WEST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.EAST;
            default -> BlockFace.NORTH;
        };
    }

    static void restore(Minecart cart) {
        cart.setDerailedVelocityMod(GROUND);
        cart.setFlyingVelocityMod(AIR);
    }

    // ---- every tick -----------------------------------------------------------------------------------------------

    /** Internal, not API. */
    public void tick(Collection<? extends Player> players) {
        if (!spins.isEmpty()) eachCart(spins.keySet(), "spin", stops::tickSpin);
        if (!lifts.isEmpty()) eachCart(lifts.keySet(), "lift", stops::tickLift);
        if (!floating.isEmpty()) eachCart(floating, "float", floats::tickFloat);
        if (!signals.isEmpty()) eachCart(signals.keySet(), "signal", stops::tickSignal);
        if (steer && !changed.isEmpty())
            for (Player player : players) work.cart(player, new RegionWork.Key("steer", player.getUniqueId()), () -> floats.steer(player), null);
    }

    /**
     * Runs {@code step} for every cart in {@code ids} on the cart's own thread (1.27.0, Folia); on Paper, Purpur and
     * Spigot at once, one after the other as before. Carts that left the world leave {@code ids}.
     */
    private void eachCart(Set<UUID> ids, String kind, java.util.function.Consumer<Minecart> step) {
        for (UUID id : List.copyOf(ids)) {
            if (!(Bukkit.getEntity(id) instanceof Minecart cart) || !cart.isValid()) { ids.remove(id); continue; }
            work.cart(cart, new RegionWork.Key(kind, id), () -> step.accept(cart), () -> ids.remove(id));
        }
    }

    // ---- no burning on lava ---------------------------------------------------------------------------------------

    /**
     * Damage goes through Core's stages, so Core decides when this runs among all Vystorm plugins. Riders of a
     * floating cart take no heat damage, a rule of this plugin: ADJUST, the same Bukkit priority (NORMAL) as before,
     * after every protection. It does not see cancelled damage.
     * Internal, not API.
     */
    public void handleSharedEvents(org.bukkit.plugin.Plugin owner, Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages stages) {
        stages.handle(owner, EntityDamageEvent.class, Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage.ADJUST, this::onRiderHeat);
    }

    /** Stage ADJUST, registered in {@link #handleSharedEvents}. */
    public void onRiderHeat(EntityDamageEvent event) {
        if (!HEAT.contains(event.getCause()) || !(event.getEntity().getVehicle() instanceof Minecart cart) || !floats.onFluid(cart)) return;
        event.setCancelled(true);
        event.getEntity().setFireTicks(0);
    }

    /** Riders never catch fire on a floating cart. */
    @EventHandler(ignoreCancelled = true)
    public void onCombust(org.bukkit.event.entity.EntityCombustEvent event) {
        Entity entity = event.getEntity();
        if (!(entity instanceof Minecart) && entity.getVehicle() instanceof Minecart cart && floats.onFluid(cart)) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onCartHeat(VehicleDamageEvent event) {
        if (event.getVehicle() instanceof Minecart cart && event.getAttacker() == null && floats.onFluid(cart)) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onCartBurn(VehicleDestroyEvent event) {
        if (event.getVehicle() instanceof Minecart cart && event.getAttacker() == null && floats.onFluid(cart)) event.setCancelled(true);
    }

    @EventHandler
    public void onUnload(org.bukkit.event.world.EntitiesUnloadEvent event) {
        for (Entity entity : event.getEntities()) if (entity instanceof Minecart cart) release(cart);
    }

    /** A cart left the world (destroyed or unloaded); see {@link CartRemovals}. */
    void removed(Minecart cart) { release(cart); }

    private void release(Minecart cart) {
        UUID id = cart.getUniqueId();
        if (changed.remove(id)) restore(cart);
        boolean wasFloating = floating.remove(id), wasLifting = lifts.remove(id) != null;
        if (wasFloating || wasLifting) cart.setGravity(true);
        if (wasFloating) fire.suppress(cart, false);
        spins.remove(id);
        signals.remove(id);
    }

    /** Internal, not API. */
    public void clear() {
        Set<UUID> modified = new HashSet<>(changed);
        modified.addAll(floating);
        modified.addAll(lifts.keySet());
        for (UUID id : modified) {
            if (!(Bukkit.getEntity(id) instanceof Minecart cart) || !work.mine(cart)) continue; // Folia: only what this thread owns
            release(cart);
        }
        changed.clear();
        floating.clear();
        spins.clear();
        lifts.clear();
        signals.clear();
    }
}
