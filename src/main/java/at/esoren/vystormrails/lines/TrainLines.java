package at.esoren.vystormrails.lines;

import at.esoren.vystormrails.RailsPlugin;
import at.esoren.vystormrails.RegionWork;
import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.network.RailClock;
import at.esoren.vystormrails.track.Track;
import java.util.*;
import org.bukkit.*;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;

/**
 * Timetables use the existing routing and station holds; they never spawn carts or load tracks.
 * Server thread (Folia: the region threads, through {@link at.esoren.vystormrails.RegionWork}). Internal, not API.
 */
public final class TrainLines implements Listener {
    private static final NamespacedKey LINE = new NamespacedKey("vystormrails", "line");
    private static final NamespacedKey INDEX = new NamespacedKey("vystormrails", "line_index");
    private static final NamespacedKey UNTIL = new NamespacedKey("vystormrails", "line_until");
    private static final NamespacedKey DIRECTION = new NamespacedKey("vystormrails", "line_direction");
    /** Internal, not API. */
    public static final NamespacedKey STATION = new NamespacedKey("vystormrails", "line_station");
    private static final NamespacedKey SPEED = new NamespacedKey("vystormrails", "line_speed");
    private static final NamespacedKey SUSPENDED = new NamespacedKey("vystormrails", "suspended_line");
    /** Written from the threads of many carts (Folia, 1.27.0): synchronized, iterated only under its lock. */
    private final Map<Minecart, String> observed = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<Minecart> waitingForRepair = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final RailsPlugin plugin;
    private TrainLineStore store;
    /** Internal, not API. */
    public TrainLines(RailsPlugin plugin) throws Exception {
        this.plugin = plugin; store = new TrainLineStore(plugin.getDataFolder().toPath().resolve("lines.yml"), plugin.core().data().files());
    }
    /** Internal, not API. */
    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin.owner);
        for (World world : plugin.getServer().getWorlds())
            for (Minecart cart : world.getEntitiesByClass(Minecart.class)) work().cart(cart, new RegionWork.Key("line-restore", cart.getUniqueId()), () -> restore(cart), null);
    }
    @EventHandler public void loaded(EntitiesLoadEvent event) {
        List<Minecart> carts = event.getEntities().stream().filter(Minecart.class::isInstance).map(Minecart.class::cast).toList();
        // next tick, each on its own thread (Folia); Core skips carts that are gone by then
        for (Minecart cart : carts) plugin.tasks().entity(cart, () -> { if (cart.isValid()) restore(cart); });
    }
    void restore(Minecart cart) {
        if (cart.getPersistentDataContainer().has(SUSPENDED, PersistentDataType.STRING)) {
            waitingForRepair.add(cart);
            return;
        }
        if (!bound(cart)) return;
        if (!valid(cart)) { fail(cart); return; }
        observed.put(cart, line(cart).id());
        var data = cart.getPersistentDataContainer(); Long due = data.get(UNTIL, PersistentDataType.LONG);
        if (due == null) return;
        try {
            BlockFace direction = BlockFace.valueOf(data.get(DIRECTION, PersistentDataType.STRING));
            double speed = data.getOrDefault(SPEED, PersistentDataType.DOUBLE, 0.4);
            if (!Track.horizontal(direction) || !Double.isFinite(speed) || speed <= 0 || due < 0)
                throw new IllegalArgumentException("Invalid saved departure");
            if (!data.has(STATION, PersistentDataType.STRING)) {
                TrainLine line = line(cart);
                int next = data.getOrDefault(INDEX, PersistentDataType.INTEGER, 0);
                data.set(STATION, PersistentDataType.STRING, line.stops().get(Math.floorMod(next - 1, line.stops().size())).station());
            }
            plugin.lineHold(cart, due, direction, speed);
        } catch (RuntimeException invalid) { fail(cart); }
    }
    /** Internal, not API. */
    public void reloadSuspended() throws Exception {
        if (waitingForRepair.isEmpty()) return;
        var file = plugin.getDataFolder().toPath().resolve("lines.yml");
        if (!java.nio.file.Files.isRegularFile(file)) return;
        TrainLineStore repaired = new TrainLineStore(file, plugin.core().data().files());
        store = repaired;
        retryServices();
    }

    /** Internal, not API. */
    public void retryServices() {
        List<Minecart> waiting;
        synchronized (waitingForRepair) { waiting = List.copyOf(waitingForRepair); }
        // each waiting cart on its own thread (Folia, 1.27.0); at once on Paper, Purpur and Spigot
        for (Minecart cart : waiting) work().cart(cart, new RegionWork.Key("line-retry", cart.getUniqueId()), () -> retry(cart), () -> waitingForRepair.remove(cart));
    }

    private RegionWork work() { RegionWork work = plugin.work(); return work == null ? RegionWork.INLINE : work; }

    private void retry(Minecart cart) {
        {
            var data = cart.getPersistentDataContainer();
            String id = data.get(SUSPENDED, PersistentDataType.STRING);
            if (id == null || !cart.isValid()) { waitingForRepair.remove(cart); return; }
            TrainLine line = store.get(cart.getWorld().getUID(), id);
            int index = data.getOrDefault(INDEX, PersistentDataType.INTEGER, -1);
            if (line == null || index < 0 || index >= line.stops().size()) { clear(cart); return; }
            if (!stationsExist(line, cart.getWorld())) return;
            data.set(LINE, PersistentDataType.STRING, id);
            data.remove(SUSPENDED);
            waitingForRepair.remove(cart);
            plugin.cartDestination(cart, line.stops().get(index).station());
            restore(cart);
        }
    }

    /** 1.27.0: the loaded carts that run on a line now (for the chunk tickets of LineChunks). */
    List<Minecart> running() {
        List<Minecart> out = new ArrayList<>();
        for (Minecart cart : candidates()) if (bound(cart)) out.add(cart);
        return out;
    }

    /** The loaded carts seen on a line; whether each still runs on it is asked on its own thread (Folia, 1.27.0). Internal, not API. */
    public List<Minecart> candidates() {
        List<Minecart> out = new ArrayList<>();
        synchronized (observed) { for (Minecart cart : observed.keySet()) if (cart.isValid()) out.add(cart); }
        return out;
    }
    /** Internal, not API. */
    public boolean bound(Minecart cart) { return assigned(cart); }
    /** Internal, not API. */
    public static boolean suspended(Minecart cart) { return cart.getPersistentDataContainer().has(SUSPENDED, PersistentDataType.STRING); }
    /** Internal, not API. */
    public static boolean assigned(Minecart cart) { return cart.getPersistentDataContainer().has(LINE, PersistentDataType.STRING); }
    private TrainLine line(Minecart cart) {
        String id = cart.getPersistentDataContainer().get(LINE, PersistentDataType.STRING);
        return id == null ? null : store.get(cart.getWorld().getUID(), id);
    }
    private boolean stationsExist(TrainLine line, World world) { return missingStation(line, world) == null; }

    private String missingStation(TrainLine line, World world) {
        Network network = plugin.network(world);
        for (TrainLine.Stop stop : line.stops()) {
            boolean found = false;
            for (Network.Station station : network.search(stop.station(), 0, 0)) {
                if (station.name().equalsIgnoreCase(stop.station()) && plugin.stationStillThere(world, station)
                        && network.stations().contains(station)) { found = true; break; }
            }
            if (!found) return stop.station();
        }
        return null;
    }
    private boolean missingStationFor(Minecart cart) {
        TrainLine line = line(cart);
        return line != null && !stationsExist(line, cart.getWorld());
    }

    private boolean valid(Minecart cart) {
        TrainLine line = line(cart); int index = cart.getPersistentDataContainer().getOrDefault(INDEX, PersistentDataType.INTEGER, -1);
        return line != null && index >= 0 && index < line.stops().size() && stationsExist(line, cart.getWorld());
    }
    /** -1 ordinary stop, 0 failed line, otherwise the durable departure deadline. Internal, not API. */
    public long arrive(Minecart cart, String station, long minimumDeparture, BlockFace direction, double speed) {
        if (!bound(cart)) return -1;
        if (!valid(cart)) {
            if (direction != null && missingStationFor(cart)) {
                var data = cart.getPersistentDataContainer();
                data.set(UNTIL, PersistentDataType.LONG, minimumDeparture);
                data.set(DIRECTION, PersistentDataType.STRING, direction.name());
                data.set(SPEED, PersistentDataType.DOUBLE, speed);
                data.set(STATION, PersistentDataType.STRING, station);
            }
            fail(cart);
            return 0;
        }
        TrainLine line = line(cart); var data = cart.getPersistentDataContainer();
        int index = data.getOrDefault(INDEX, PersistentDataType.INTEGER, 0);
        if (!line.stops().get(index).station().equalsIgnoreCase(station)) return -1;
        if (direction == null) { fail(cart); return 0; }
        long due = line.departure(index, minimumDeparture);
        long late = minimumDeparture - (due - line.periodSeconds() * 1000L);
        if (late >= 0 && late <= plugin.lateGraceMillis()) due = minimumDeparture;
        data.set(INDEX, PersistentDataType.INTEGER, line.next(index)); data.set(UNTIL, PersistentDataType.LONG, due);
        data.set(STATION, PersistentDataType.STRING, station);
        data.set(DIRECTION, PersistentDataType.STRING, direction.name()); data.set(SPEED, PersistentDataType.DOUBLE, speed);
        plugin.cartDestination(cart, line.stops().get(line.next(index)).station());
        return due;
    }
    /** Internal, not API. */
    public boolean depart(Minecart cart) {
        if (!bound(cart)) return true;
        if (!valid(cart)) { fail(cart); return false; }
        var data = cart.getPersistentDataContainer(); data.remove(STATION); data.remove(UNTIL); data.remove(DIRECTION); data.remove(SPEED); return true;
    }
    private void fail(Minecart cart) {
        TrainLine line = line(cart);
        String missing = line == null ? null : missingStation(line, cart.getWorld());
        if (missing != null) {
            var data = cart.getPersistentDataContainer();
            data.set(SUSPENDED, PersistentDataType.STRING, line.id());
            data.remove(LINE);
            waitingForRepair.add(cart);
            observed.remove(cart);
            cart.setVelocity(new Vector());
            plugin.cancelLineHold(cart);
            java.util.logging.Logger.getLogger("VystormRails").warning("Service " + line.id() + ", cart " + cart.getUniqueId() + ", missing stop " + missing);
            for (Entity rider : cart.getPassengers()) if (rider instanceof Player player)
                plugin.lang().send(player, "rail-missing-stop", "line", line.id(), "cart", cart.getUniqueId(), "stop", missing);
            return;
        }
        clear(cart);
        for (Entity rider : cart.getPassengers()) if (rider instanceof Player player) plugin.lang().send(player, "line-failed");
    }
    private void clear(Minecart cart) {
        observed.remove(cart);
        waitingForRepair.remove(cart);
        var data = cart.getPersistentDataContainer();
        for (NamespacedKey key : List.of(LINE, INDEX, UNTIL, DIRECTION, SPEED, STATION, SUSPENDED)) data.remove(key);
        plugin.cartDestination(cart, null); plugin.cancelLineHold(cart); cart.setVelocity(new Vector());
    }
    /** Tab completion for the words after {@code /rails line}: the action first, then the id of an existing line. Internal, not API. */
    public static List<String> suggest(int wordIndex, String firstWord, Collection<String> lineIds) {
        if (wordIndex == 0) return List.of("list", "show", "assign", "stop", "delete", "create");
        if (wordIndex == 1 && firstWord != null) {
            String action = firstWord.toLowerCase(Locale.ROOT);
            if (action.equals("show") || action.equals("assign") || action.equals("delete")) return List.copyOf(lineIds);
        }
        return List.of();
    }
    /** Internal, not API. */
    public List<String> lineIds(World world) { return store.all(world.getUID()).stream().map(TrainLine::id).toList(); }
    /** Internal, not API. */
    public void command(Player player, String raw) {
        String[] words = raw == null ? new String[0] : raw.strip().split("\\s+", 4);
        if (words.length == 0 || words[0].equalsIgnoreCase("list")) {
            for (TrainLine line : store.all(player.getWorld().getUID())) preview(player, line); return;
        }
        String action = words[0].toLowerCase(Locale.ROOT), id = words.length > 1 ? words[1].toLowerCase(Locale.ROOT) : "";
        try {
            if (action.equals("create") && words.length == 1) {
                if (!player.hasPermission("vystormrails.train")) plugin.lang().send(player, "denied");
                else plugin.lineMenu(player);
                return;
            }
            if (action.equals("create") && words.length != 4) { plugin.lang().send(player, "line-usage"); return; }
            if (action.equals("create")) {
                if (!player.hasPermission("vystormrails.train")) { plugin.lang().send(player, "denied"); return; }
                if (store.get(player.getWorld().getUID(), id) != null) { plugin.lang().send(player, "line-exists"); return; }
                TrainLine line = new TrainLine(id, player.getUniqueId(), player.getWorld().getUID(), Integer.parseInt(words[2]), TrainLine.parseStops(words[3]));
                if (!stationsExist(line, player.getWorld())) { plugin.lang().send(player, "line-missing"); return; }
                store.put(line); plugin.lang().send(player, "line-saved", "line", id); preview(player, line); return;
            }
            if (action.equals("stop")) {
                Minecart cart = ownedCart(player); if (cart == null) return;
                if (!bound(cart) && !cart.getPersistentDataContainer().has(SUSPENDED, PersistentDataType.STRING)) { plugin.lang().send(player, "line-no-service"); return; }
                clear(cart); plugin.lang().send(player, "line-stopped"); return;
            }
            TrainLine line = store.get(player.getWorld().getUID(), id);
            if (line == null) { plugin.lang().send(player, "line-missing"); return; }
            if (action.equals("show")) { preview(player, line); return; }
            if (action.equals("delete")) {
                if (!line.editable(player.getUniqueId(), player.hasPermission("vystormrails.admin"))) { plugin.lang().send(player, "denied"); return; }
                plugin.core().dialogs().confirm(plugin.owner, player, plugin.lang().plain(player, "line-delete-title", "line", id),
                        plugin.lang().plain(player, "line-delete-impact", "line", id), () -> delete(player, line), () -> {},
                        p -> canDelete(p, line));
                return;
            }
            if (action.equals("assign")) {
                Minecart cart = ownedCart(player); if (cart == null) return;
                if (!stationsExist(line, player.getWorld())) { plugin.lang().send(player, "line-missing"); return; }
                clear(cart); var data = cart.getPersistentDataContainer();
                data.set(LINE, PersistentDataType.STRING, id); data.set(INDEX, PersistentDataType.INTEGER, 0);
                plugin.cartDestination(cart, line.stops().getFirst().station());
                observed.put(cart, id);
                plugin.lang().send(player, "line-assigned", "line", id); return;
            }
        } catch (IllegalArgumentException invalid) { plugin.lang().send(player, "line-timing"); return; }
        catch (java.io.IOException failure) { plugin.getLogger().warning("Cannot save train timetable: " + failure); plugin.lang().send(player, "line-save-failed"); return; }
        plugin.lang().send(player, "line-usage");
    }
    private boolean canDelete(Player player, TrainLine line) {
        return player.isOnline() && player.hasPermission("vystormrails.use") && plugin.activeLines() == this
                && player.getWorld().getUID().equals(line.world()) && store.get(line.world(), line.id()) == line
                && line.editable(player.getUniqueId(), player.hasPermission("vystormrails.admin"));
    }

    private void delete(Player player, TrainLine line) {
        if (!canDelete(player, line)) return;
        try { store.remove(line); }
        catch (java.io.IOException failure) { plugin.lang().send(player, "line-save-failed"); return; }
        for (Minecart cart : player.getWorld().getEntitiesByClass(Minecart.class)) work().cart(cart, new RegionWork.Key("line-delete " + line.id(), cart.getUniqueId()), () -> {
            if (line.id().equals(cart.getPersistentDataContainer().get(LINE, PersistentDataType.STRING))
                    || line.id().equals(cart.getPersistentDataContainer().get(SUSPENDED, PersistentDataType.STRING))) fail(cart);
        }, null);
        plugin.lang().send(player, "line-deleted", "line", line.id());
    }

    private Minecart ownedCart(Player player) {
        Minecart cart = plugin.cartOf(player);
        if (cart == null) { plugin.lang().send(player, "no-cart"); return null; }
        if (!player.hasPermission("vystormrails.train") || !plugin.lineAssignable(cart, player)) {
            plugin.lang().send(player, "line-cart-denied"); return null;
        }
        return cart;
    }
    private void preview(Player player, TrainLine line) {
        plugin.lang().send(player, "line-preview", "line", line.id(), "period", Integer.toString(line.periodSeconds()),
                "stops", String.join(" → ", line.stops().stream().map(stop -> stop.station() + " @+" + stop.offsetSeconds() + "s").toList()));
    }
    /** Internal, not API. */
    public void departures(Player player, String stationName) {
        Network.Station station = stationName == null || stationName.isBlank() ? plugin.nearestStation(player) : plugin.favoriteStation(player, stationName);
        if (station == null) { plugin.lang().send(player, "line-missing"); return; }
        plugin.lang().send(player, "line-board", "station", station.name());
        List<Departure> board = board(player.getWorld().getUID(), station.name(), System.currentTimeMillis());
        for (Departure d : board) plugin.lang().send(player, d.observed() ? "rail-running" : "rail-timetable", "time", RailClock.clockTime(d.due()) + " · " + d.line(), "next", d.next());
        if (board.isEmpty()) plugin.lang().send(player, "line-board-empty");
    }

    /** One departure of {@link #departures}: line id, seconds until it leaves, the next stop. Internal, not API. */
    public record Departure(String line, long seconds, String next, long due, boolean observed) {
        /** Internal, not API. */
        public Departure(String line, long seconds, String next) { this(line, seconds, next, 0, false); }
    }

    /** The same chronological departures serve chat, panel and chest views. Internal, not API. */
    public List<Departure> board(java.util.UUID world, String station, long now) {
        Set<String> running = new HashSet<>();
        observed.forEach((cart, line) -> { if (cart.isValid() && cart.getWorld().getUID().equals(world)) running.add(line); });
        List<Departure> out = new java.util.ArrayList<>();
        for (TrainLine line : store.all(world)) for (int index = 0; index < line.stops().size(); index++) {
            if (!line.stops().get(index).station().equalsIgnoreCase(station)) continue;
            out.add(new Departure(line.id(), (line.departure(index, now) - now + 999) / 1000, line.stops().get(line.next(index)).station(), line.departure(index, now), running.contains(line.id())));
        }
        out.sort(Comparator.comparingLong(Departure::seconds).thenComparing(Departure::line));
        return out;
    }
}
