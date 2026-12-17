package at.esoren.vystormrails.trains;

import at.esoren.vystormrails.config.ConfigNumbers;
import at.esoren.vystormrails.RailsFlags;
import at.esoren.vystormrails.RegionWork;
import Vystorm.vystorm_core.lang.Lang;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

/**
 * Trains: right-click a cart with a chain, then a second cart, and they are coupled. A train runs as one: the cart in
 * front drives (powered rails, stations, signals, braking), the others follow at a fixed spacing and are pushed when the
 * front is pushed. Sneak + right-click with the chain uncouples a cart. Links are stored on the carts themselves and
 * survive restarts and chunk unloads.
 * Server thread (Folia: each cart's region thread, through {@link at.esoren.vystormrails.RegionWork}).
 * Internal, not API.
 */
public final class Trains implements Listener {
    private record Selection(UUID cart, long until) {}

    private final Plugin plugin;
    private final Lang lang;
    private final NamespacedKey linksKey;
    private final Couplings couplings = new Couplings();
    private final Set<UUID> missingNotified = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<UUID, Selection> selected = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Location> lastSeen = new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<UUID> trailing = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Catch-up speed each follower got on top of the train speed, so it is not mistaken for the train speed next tick. */
    /** Catch-up speed each follower got on top of the train speed last tick, kept per train (1.27.0: trains tick on their own threads on Folia). */
    private final Map<UUID, Double> corrections = new java.util.concurrent.ConcurrentHashMap<>();
    /** Swapped as a whole by load(); carts on other region threads never see it half filled. */
    private volatile Set<Material> couplers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Hands train ticks and partner updates to the owning thread (Folia); at once elsewhere and in tests. */
    private RegionWork work = RegionWork.INLINE;
    private Predicate<UUID> held = cart -> false;
    private boolean enabled = true;
    private double spacing = 1.6, reach = 3, breakDistance = 6, cap = 1.5;
    private int maxLength = 8;

    private final RailsFlags flags;

    /** Internal, not API. */
    public Trains(Plugin plugin, Lang lang) { this(plugin, lang, RailsFlags.NONE); }

    /** Internal, not API. */
    public Trains(Plugin plugin, Lang lang, RailsFlags flags) {
        this.flags = flags;
        this.plugin = plugin;
        this.lang = lang;
        this.linksKey = new NamespacedKey(plugin, "coupled");
    }

    /** Carts that wait at a station or signal right now; a train with such a cart stands still. Internal, not API. */
    public void held(Predicate<UUID> held) { this.held = held; }

    /** Internal, not API. */
    public void load(ConfigurationSection config, double cap) {
        this.cap = cap;
        Set<Material> couplers = java.util.concurrent.ConcurrentHashMap.newKeySet();
        enabled = config == null || config.getBoolean("enabled", true);
        if (config == null) config = new org.bukkit.configuration.MemoryConfiguration();
        String coupler = config.getString("coupler", "*CHAIN").strip().toUpperCase(Locale.ROOT);
        if (coupler.startsWith("*")) {
            for (Material material : Material.values()) if (!material.name().startsWith("LEGACY_") && material.name().endsWith(coupler.substring(1)) && material.isItem()) couplers.add(material);
        } else {
            Material material = Material.matchMaterial(coupler);
            if (material != null) couplers.add(material);
        }
        if (couplers.isEmpty() && enabled) plugin.getLogger().warning("trains.coupler: no item matches " + coupler);
        this.couplers = couplers;
        spacing = Math.clamp(ConfigNumbers.read(config, "spacing", 1.6), 1.1, 4);
        reach = Math.clamp(ConfigNumbers.read(config, "couple-distance", 3), 1.5, 8);
        breakDistance = Math.clamp(ConfigNumbers.read(config, "break-distance", 6), spacing + 1, 16);
        maxLength = Math.clamp(config.getInt("max-length", 8), 2, 64);
    }

    /** Internal, not API. */
    public boolean coupled(UUID cart) { return enabled && couplings.coupled(cart); }

    /** True for a coupled cart that is not the front of its train right now: stations and switches leave it alone. Internal, not API. */
    public boolean trailing(UUID cart) { return enabled && trailing.contains(cart); }

    /** Internal, not API. */
    public boolean sameTrain(UUID a, UUID b) { return enabled && couplings.sameTrain(a, b); }

    /** This cart's train from one end to the other. Internal, not API. */
    public List<UUID> train(UUID cart) { return couplings.train(cart); }

    /** Number of carts in this cart's train (1 when not coupled). Internal, not API. */
    public int length(UUID cart) { return couplings.train(cart).size(); }

    // ---- coupling -------------------------------------------------------------------------------------------------

    /**
     * Clicks on entities go through Core's stages, so Core decides when this runs among all Vystorm plugins. Coupling
     * with the coupler item is the feature itself and consumes the click: ACT, after every protection and rule. It does
     * not see a cancelled click.
     * Internal, not API.
     */
    public void handleSharedEvents(Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages stages) {
        stages.handle(plugin, PlayerInteractEntityEvent.class, Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage.ACT, this::onInteract);
    }

    /** Stage ACT, registered in {@link #handleSharedEvents}. */
    public void onInteract(PlayerInteractEntityEvent event) {
        if (!enabled || event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof Minecart cart)) return;
        Player player = event.getPlayer();
        if (!couplers.contains(player.getInventory().getItemInMainHand().getType())) return;
        if (!flags.allowedOrTell(RailsFlags.Key.TRAINS, player, cart.getLocation())) return;
        if (!player.hasPermission("vystormrails.train")) { event.setCancelled(true); lang.send(player, "denied"); return; }
        if (!ownsOrManages(player, cart)) return;
        UUID id = cart.getUniqueId();
        if (player.isSneaking()) {
            event.setCancelled(true);
            selected.remove(player.getUniqueId());
            if (!maySplitNeighbours(player, cart)) return;
            if (uncouple(cart)) {
                lang.send(player, "train-uncoupled");
                cart.getWorld().playSound(cart.getLocation(), Sound.BLOCK_CHAIN_BREAK, 0.8f, 1f);
            } else lang.send(player, "train-not-coupled");
            return;
        }
        Selection selection = selected.get(player.getUniqueId());
        Minecart first = selection != null && selection.until() > System.currentTimeMillis() && Bukkit.getEntity(selection.cart()) instanceof Minecart other && work.mine(other)
                && other.isValid() && !other.getUniqueId().equals(id) ? other : null;
        if (first != null && !mayLink(player, first)) return;
        event.setCancelled(true);
        if (first == null) {
            selected.put(player.getUniqueId(), new Selection(id, System.currentTimeMillis() + 30_000));
            lang.send(player, "train-selected");
            cart.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, cart.getLocation().add(0, 0.6, 0), 8, 0.3, 0.2, 0.3);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.4f);
            return;
        }
        if (first.getWorld() != cart.getWorld() || first.getLocation().distance(cart.getLocation()) > reach) {
            lang.send(player, "train-too-far", "distance", Long.toString(Math.round(reach)));
            return;
        }
        Couplings.Refusal refusal = couplings.check(first.getUniqueId(), id, maxLength);
        if (refusal != null) {
            lang.send(player, switch (refusal) {
                case FULL -> "train-full";
                case TOO_LONG -> "train-too-long";
                default -> "train-same";
            }, "max", Integer.toString(maxLength));
            return;
        }
        selected.remove(player.getUniqueId());
        couplings.link(first.getUniqueId(), id);
        store(first);
        store(cart);
        seen(first);
        seen(cart);
        lang.send(player, "train-coupled", "cars", Integer.toString(length(id)));
        cart.getWorld().playSound(cart.getLocation(), Sound.BLOCK_CHAIN_PLACE, 1f, 1f);
        Location from = first.getLocation().add(0, 0.5, 0), to = cart.getLocation().add(0, 0.5, 0);
        Vector step = to.toVector().subtract(from.toVector()).multiply(1 / 6.0);
        for (int i = 0; i <= 6; i++) cart.getWorld().spawnParticle(Particle.CRIT, from.clone().add(step.clone().multiply(i)), 2, 0.05, 0.05, 0.05, 0);
    }

    /** Uncouples the cart from its neighbours; false when it was not coupled. Internal, not API. */
    public boolean uncouple(Minecart cart) {
        List<UUID> partners = couplings.unlinkAll(cart.getUniqueId());
        if (partners.isEmpty()) return false;
        store(cart);
        for (UUID partner : partners) {
            if (Bukkit.getEntity(partner) instanceof Minecart other) storeLater(other);
            if (!couplings.coupled(partner)) lastSeen.remove(partner);
        }
        trailing.remove(cart.getUniqueId());
        lastSeen.remove(cart.getUniqueId());
        return true;
    }

    /** Internal, not API. */
    public boolean maySplit(Player player, Minecart cart) {
        return mayLink(player, cart) && maySplitNeighbours(player, cart);
    }

    private boolean maySplitNeighbours(Player player, Minecart cart) {
        for (UUID neighbour : couplings.neighbours(cart.getUniqueId())) {
            if (!(Bukkit.getEntity(neighbour) instanceof Minecart member) || !work.mine(member)) { lang.send(player, "denied"); return false; }
            if (!mayLink(player, member)) return false;
        }
        return true;
    }

    private boolean mayLink(Player player, Minecart cart) {
        if (!flags.allowedOrTell(RailsFlags.Key.TRAINS, player, cart.getLocation())) return false;
        return ownsOrManages(player, cart);
    }

    private boolean ownsOrManages(Player player, Minecart cart) {
        String owner = cart.getPersistentDataContainer().get(new NamespacedKey(plugin, "owner"), PersistentDataType.STRING);
        if (owner == null || owner.equals(player.getUniqueId().toString()) || player.hasPermission("vystormrails.admin")
                || player.hasPermission("vystormrails.train.manage")) return true;
        lang.send(player, "denied");
        return false;
    }

    private void store(Minecart cart) {
        List<UUID> neighbours = couplings.neighbours(cart.getUniqueId());
        if (neighbours.isEmpty()) cart.getPersistentDataContainer().remove(linksKey);
        else cart.getPersistentDataContainer().set(linksKey, PersistentDataType.STRING, Couplings.format(neighbours));
    }

    private void seen(Entity cart) { lastSeen.put(cart.getUniqueId(), cart.getLocation()); }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) { selected.remove(event.getPlayer().getUniqueId()); }

    /** Links come back with the carts when their chunk loads. */
    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) if (entity instanceof Minecart cart) restore(cart);
    }

    /** Reads the links of every cart that is already loaded (plugin start, reload). Internal, not API. */
    public void restoreLoaded() {
        for (World world : Bukkit.getWorlds())
            for (Minecart cart : world.getEntitiesByClass(Minecart.class)) work.cart(cart, new RegionWork.Key("restore", cart.getUniqueId()), () -> restore(cart), null);
    }

    /**
     * Links stored on a cart come back. A partner that is known to be gone is dropped at once; a partner that is not
     * loaded is expected near this cart, and is dropped once everything around here is loaded and it still does not
     * show up (it was removed while this cart's chunk was not loaded).
     */
    private void restore(Minecart cart) {
        String stored = cart.getPersistentDataContainer().get(linksKey, PersistentDataType.STRING);
        if (stored == null) return;
        seen(cart);
        if (couplings.restore(cart.getUniqueId(), Couplings.parse(stored))) store(cart);
        for (UUID partner : couplings.neighbours(cart.getUniqueId()))
            if (!(Bukkit.getEntity(partner) instanceof Minecart)) lastSeen.putIfAbsent(partner, cart.getLocation());
    }

    // ---- every tick -----------------------------------------------------------------------------------------------

    /** Hands train ticks to the thread of their first loaded car (1.27.0, Folia); at once everywhere else. Internal, not API. */
    public void work(RegionWork work) { this.work = work == null ? RegionWork.INLINE : work; }

    /**
     * Every tick: each train runs on the thread of its first loaded car, which owns the cars behind it (on Paper,
     * Purpur and Spigot all trains at once, one after the other as before). Carts no longer coupled stop following.
     * Internal, not API.
     */
    public void tick() {
        if (!enabled) { trailing.clear(); corrections.clear(); return; }
        if (couplings.carts() == 0) { trailing.clear(); corrections.clear(); return; }
        List<List<UUID>> trains = couplings.trains();
        Set<UUID> coupled = new HashSet<>();
        for (List<UUID> ids : trains) coupled.addAll(ids);
        trailing.retainAll(coupled);
        corrections.keySet().retainAll(coupled);
        for (List<UUID> ids : trains) {
            Minecart lead = null;
            for (UUID id : ids) if (Bukkit.getEntity(id) instanceof Minecart cart && cart.isValid()) { lead = cart; break; }
            if (lead == null) tickTrain(ids); // nothing loaded: only bookkeeping, no cart is touched
            else work.cart(lead, new RegionWork.Key("train", ids.getFirst()), () -> tickTrain(ids), null);
        }
    }

    /** One tick of one train, on the thread of its first loaded car; cars of another region count as not loaded. */
    private void tickTrain(List<UUID> ids) {
        Map<UUID, Double> last = new HashMap<>();
        for (UUID id : ids) { Double correction = corrections.remove(id); if (correction != null) last.put(id, correction); }
        List<Minecart> carts = new ArrayList<>(ids.size());
        boolean complete = true;
        for (UUID id : ids) {
            Entity entity = Bukkit.getEntity(id);
            if (entity instanceof Minecart cart && cart.isValid() && work.mine(cart)) carts.add(cart);
            else {
                complete = false;
                if (!(entity instanceof Minecart) || !entity.isValid()) forgetIfGone(id); // in another region it is not gone
            }
        }
        if (!complete) { // part of the train is in an unloaded chunk: wait until it is back
            for (UUID id : ids) if (lastSeen.containsKey(id) && carts.stream().noneMatch(member -> member.getUniqueId().equals(id)) && missingNotified.add(id)) {
                Location seen = lastSeen.get(id);
                String position = seen.getBlockX() + ", " + seen.getBlockY() + ", " + seen.getBlockZ();
                plugin.getLogger().info("Train waiting for car " + id + " near " + seen.getWorld().getName() + " " + position);
                for (Minecart car : carts) for (Entity rider : car.getPassengers())
                    if (rider instanceof Player player) lang.send(player, "rail-missing-car", "cart", id, "position", position);
            }
            for (Minecart cart : carts) cart.setVelocity(new Vector());
            return; // the cars keep their roles until the train is complete again
        }
        missingNotified.removeAll(ids);
        for (UUID id : ids) couplings.present(id);
        Set<UUID> nowTrailing = new HashSet<>();
        if (checkLinks(carts)) run(carts, nowTrailing, last);
        ids.forEach(trailing::remove);
        trailing.addAll(nowTrailing);
    }

    /** Writes the cart's links on its own thread (another region on Folia); at once elsewhere. */
    private void storeLater(Minecart cart) {
        work.cart(cart, new RegionWork.Key("links", cart.getUniqueId()), () -> store(cart), null);
    }

    /**
     * A cart missing for two seconds although every chunk around its last place (or, after a restart, around the partner
     * that remembered it) is loaded with its entities is gone for good (broken, picked up, removed while its partner was
     * not loaded): uncouple it.
     */
    private void forgetIfGone(UUID id) {
        Location last = lastSeen.get(id);
        World world = last == null ? null : last.getWorld();
        boolean checkable = world != null && Couplings.areaLoaded(last.getX(), last.getZ(), breakDistance,
                (x, z) -> work.mine(world, x, z) && world.isChunkLoaded(x, z) && world.getChunkAt(x, z).isEntitiesLoaded());
        List<UUID> partners = couplings.missing(id, checkable, 40);
        if (partners.isEmpty()) return;
        for (UUID partner : partners) {
            if (Bukkit.getEntity(partner) instanceof Minecart other) storeLater(other);
            if (!couplings.coupled(partner)) lastSeen.remove(partner);
        }
        missingNotified.remove(id);
        lastSeen.remove(id);
        trailing.remove(id);
    }

    /** A coupled cart that is destroyed or removed (not just unloaded) is uncoupled at once; partners not loaded drop it when they load. Internal, not API. */
    public void removed(Minecart cart, boolean unloaded) {
        if (unloaded) return;
        UUID id = cart.getUniqueId();
        if (!couplings.coupled(id) && !cart.getPersistentDataContainer().has(linksKey, PersistentDataType.STRING)) return;
        for (UUID partner : couplings.removed(id)) {
            if (Bukkit.getEntity(partner) instanceof Minecart other && !other.getUniqueId().equals(id)) storeLater(other);
            if (!couplings.coupled(partner)) lastSeen.remove(partner);
        }
        missingNotified.remove(id);
        lastSeen.remove(id);
        trailing.remove(id);
    }

    /** Breaks links between carts that got too far apart (derailed, teleported); false when anything broke. */
    private boolean checkLinks(List<Minecart> carts) {
        boolean intact = true;
        for (int i = 1; i < carts.size(); i++) {
            Minecart a = carts.get(i - 1), b = carts.get(i);
            if (a.getWorld() == b.getWorld() && a.getLocation().distanceSquared(b.getLocation()) <= breakDistance * breakDistance) continue;
            couplings.unlink(a.getUniqueId(), b.getUniqueId());
            store(a);
            store(b);
            for (Minecart cart : List.of(a, b))
                for (Entity rider : cart.getPassengers()) if (rider instanceof Player player) lang.actionBar(player, "train-broke");
            intact = false;
        }
        for (Minecart cart : carts) seen(cart);
        return intact;
    }

    /**
     * One tick of a train: the fastest cart sets the speed, the cart at the front in that direction leads, every other
     * cart follows the one before it at the spacing. A train with a waiting cart stands still and closes up.
     */
    private void run(List<Minecart> carts, Set<UUID> nowTrailing, Map<UUID, Double> lastCorrections) {
        int n = carts.size();
        Vector[] position = new Vector[n];
        for (int i = 0; i < n; i++) position[i] = carts.get(i).getLocation().toVector().setY(0);
        boolean waiting = false;
        double speed = 0;
        for (int i = 0; i < n; i++) {
            Minecart cart = carts.get(i);
            if (held.test(cart.getUniqueId())) waiting = true;
            // towards the first cart of the list, without the catch-up speed this cart got last tick
            Vector forward = i > 0 ? position[i - 1].clone().subtract(position[i]) : position[0].clone().subtract(position[1]);
            if (forward.lengthSquared() < 1.0E-6) continue;
            double along = cart.getVelocity().setY(0).dot(forward.normalize()) - lastCorrections.getOrDefault(cart.getUniqueId(), 0.0);
            if (Math.abs(along) > Math.abs(speed)) speed = along;
        }
        boolean backwards;
        if (waiting || Math.abs(speed) < 0.005) {
            speed = 0;
            backwards = trailing.contains(carts.getFirst().getUniqueId()); // keep the last front
        } else backwards = speed < 0;
        List<Minecart> order = new ArrayList<>(carts);
        if (backwards) java.util.Collections.reverse(order);
        Vector[] at = new Vector[n];
        for (int i = 0; i < n; i++) at[i] = order.get(i).getLocation().toVector().setY(0);
        double pace = Math.min(Math.min(Math.abs(speed), cap), order.getFirst().getMaxSpeed()); // the front brakes for the train

        Minecart front = order.getFirst();
        if (pace > 0 && !held.test(front.getUniqueId())) {
            Vector own = front.getVelocity();
            Vector ahead = at[0].clone().subtract(at[1]);
            Vector horizontal = own.clone().setY(0);
            Vector direction = horizontal.lengthSquared() > 1.0E-4 && horizontal.dot(ahead) > 0 ? horizontal.normalize()
                    : ahead.lengthSquared() > 1.0E-6 ? ahead.normalize() : null;
            if (direction != null) {
                front.setVelocity(direction.multiply(pace).setY(own.getY()));
            }
        }
        for (int i = 1; i < n; i++) {
            Minecart cart = order.get(i);
            nowTrailing.add(cart.getUniqueId());
            if (held.test(cart.getUniqueId())) continue;
            Vector toNext = at[i - 1].clone().subtract(at[i]);
            double gap = toNext.length();
            if (gap < 1.0E-3) continue;
            if (pace == 0 && Math.abs(gap - spacing) < 0.3) continue; // parked and close enough: let it rest
            double follow = Couplings.follow(gap, spacing, pace, cap);
            cart.setMaxSpeed(Math.max(cart.getMaxSpeed(), Math.min(cap, Math.abs(follow) + 0.05)));
            cart.setVelocity(toNext.multiply(follow / gap).setY(cart.getVelocity().getY()));
            corrections.put(cart.getUniqueId(), (backwards ? -1 : 1) * (follow - pace));
        }
    }

    /** Internal, not API. */
    public void clear() {
        couplings.clear();
        selected.clear();
        lastSeen.clear();
        corrections.clear();
        trailing.clear();
    }
}
