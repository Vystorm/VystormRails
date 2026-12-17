package at.esoren.vystormrails.menu;

import at.esoren.vystormrails.RailSwitches;
import at.esoren.vystormrails.RailsPlugin;
import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.network.RailClock;
import Vystorm.vystorm_core.compat.InventoryCompatInterface;
import Vystorm.vystorm_core.lang.Lang;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * One station as a chest (1.23.0): its next departures and the day ticket, for players without a Vystorm Screen.
 * The caller supplies the return view so inspecting a station preserves the map or directory position.
 * Server thread only.
 * Internal, not API.
 */
public final class StationMenu implements InventoryHolder {
    static final int SLOT_STATION = 4, SLOT_FIRST_DEPARTURE = 9, MAX_DEPARTURES = 9, SLOT_BACK = 18, SLOT_TICKET = 22;

    private final RailsPlugin plugin;
    private final UUID world;
    private final String station;
    private Runnable back;
    private int page;
    private Inventory inventory;

    private StationMenu(RailsPlugin plugin, Player player, String station) {
        this.plugin = plugin;
        this.world = player.getWorld().getUID();
        this.station = station;
    }

    @Override public Inventory getInventory() { return inventory; }

    static void open(RailsPlugin plugin, Player player, String station) {
        open(plugin, player, station, () -> NetworkMenu.open(plugin, player));
    }

    static void open(RailsPlugin plugin, Player player, String station, Runnable back) {
        StationMenu menu = new StationMenu(plugin, player, station);
        menu.back = back;
        menu.inventory = plugin.core().compat().platform().createInventory(menu, 27, plugin.lang().component(player, "map-station", "station", station));
        menu.render(player);
        player.openInventory(menu.inventory);
    }

    private void render(Player player) {
        Lang lang = plugin.lang();
        inventory.clear();
        RailsPanel.Board board = plugin.board(player, station);
        List<Component> lore = new ArrayList<>();
        if (board != null && board.tickets())
            lore.add(lang.component(player, "panel-fare-line", "fare", board.fare() == null ? lang.plain(player, "panel-fare-free") : board.fare()));
        inventory.setItem(SLOT_STATION, named(new ItemStack(Material.BELL), lang.component(player, "map-station", "station", station), lore));
        if (board != null && board.departures() != null) {
            if (board.departures().isEmpty())
                inventory.setItem(SLOT_FIRST_DEPARTURE + 4, named(new ItemStack(Material.CLOCK), lang.component(player, "line-board-empty"), List.of()));
            int slot = SLOT_FIRST_DEPARTURE;
            int pages = Math.max(1, Math.ceilDiv(board.departures().size(), MAX_DEPARTURES));
            page = Math.clamp(page, 0, pages - 1);
            if (page > 0) control(player, 19, Material.ARROW, "rails-prev");
            if (page + 1 < pages) control(player, 21, Material.ARROW, "rails-next");
            inventory.setItem(20, named(new ItemStack(Material.PAPER), lang.component(player, "rails-page", "page", page + 1, "pages", pages), List.of()));
            for (TrainLines.Departure d : board.departures().stream().skip((long) page * MAX_DEPARTURES).limit(MAX_DEPARTURES).toList()) {
                inventory.setItem(slot++, named(new ItemStack(Material.CLOCK), d.due() > 0
                        ? lang.component(player, d.observed() ? "rail-running" : "rail-timetable", "time", RailClock.clockTime(d.due()) + " · " + d.line(), "next", d.next())
                        : lang.component(player, "line-departure", "line", d.line(),
                        "seconds", Long.toString(d.seconds()), "next", d.next()), List.of()));
            }
        }
        if (RailSwitches.on(plugin.getConfig(), RailSwitches.FAVORITES))
            control(player, 23, Material.NETHER_STAR, plugin.saved(player, station) ? "rails-saved" : "rails-save");
        if (player.hasPermission("vystormrails.fare")) control(player, 24, Material.GOLD_INGOT, "rails-edit-fare");
        control(player, 26, Material.MINECART, "panel-destination");
        inventory.setItem(SLOT_BACK, named(new ItemStack(Material.ARROW), lang.component(player, "panel-back"), List.of()));
        if (board != null && board.tickets()) {
            List<Component> ticket = new ArrayList<>();
            ticket.add(board.expiry() > 0 ? lang.component(player, "ticket-expiry", "minutes", Math.max(0, Math.ceilDiv(board.expiry() - System.currentTimeMillis(), 60_000L)), "expiry", RailClock.clockTime(board.expiry()))
                    : board.ticketHours() > 0 ? lang.component(player, "panel-ticket-valid", "hours", board.ticketHours())
                    : lang.component(player, "panel-ticket-none", "price", board.ticketPrice()));
            if (board.mayBuy()) ticket.add(lang.component(player, "panel-buy-ticket-confirm", "price", board.ticketPrice()));
            ItemStack item = named(new ItemStack(Material.PAPER), lang.component(player, board.mayBuy() ? "panel-buy-ticket" : "rail-free-rider"), ticket);
            inventory.setItem(SLOT_TICKET, item);
        }
    }

    private void control(Player player, int slot, Material material, String key) {
        inventory.setItem(slot, named(new ItemStack(material), plugin.lang().component(player, key), List.of()));
    }

    private ItemStack named(ItemStack item, Component name, List<Component> lore) {
        plugin.core().compat().platform().editMeta(item, meta -> {
            plugin.core().compat().platform().displayName(meta, name.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            plugin.core().compat().platform().lore(meta, lore.stream().map(line -> line.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)).toList());
        });
        return item;
    }

    /** One click; package-private for tests. True when the chest stays open. */
    boolean click(Player player, int slot) {
        switch (slot) {
            case SLOT_BACK -> {
                back.run();
                return false;
            }
            case SLOT_TICKET -> {
                RailsPanel.Board board = plugin.board(player, station);
                if (board == null || !board.tickets() || !player.hasPermission("vystormrails.ticket")) return true;
                plugin.confirmTicket(player, () -> { if (world.equals(player.getWorld().getUID())) open(plugin, player, station, back); });
                return false;
            }
            case 19 -> page--;
            case 21 -> page++;
            case 23 -> plugin.favorite(player, station);
            case 24 -> {
                plugin.editFare(player, station, () -> open(plugin, player, station, back));
                return false;
            }
            case 26 -> {
                if (plugin.favoriteStation(player, station) != null) plugin.setDestination(player, station);
            }
            default -> { }
        }
        render(player);
        return true;
    }

    /** Internal, not API. */
    public static final class Clicks implements Listener {
        private final RailsPlugin plugin;
        private final InventoryCompatInterface inventory;

        /** Internal, not API. */
        public Clicks(RailsPlugin plugin, InventoryCompatInterface inventory) { this.plugin = plugin; this.inventory = inventory; }

        @EventHandler
        public void onClick(InventoryClickEvent event) {
            if (!(inventory.top(event.getView()).getHolder() instanceof StationMenu menu)) return;
            event.setCancelled(true);
            if (event.getClickedInventory() != inventory.top(event.getView()) || !(event.getWhoClicked() instanceof Player player)) return;
            if (!player.hasPermission("vystormrails.use") || !menu.world.equals(player.getWorld().getUID())) return;
            int slot = event.getSlot();
            // opening another menu or paying never from inside the click event
            plugin.nextTick(player, () -> {
                if (player.isOnline() && player.hasPermission("vystormrails.use") && menu.world.equals(player.getWorld().getUID())
                        && menu.inventory.getViewers().contains(player) && menu.inventory.getItem(slot) != null) menu.click(player, slot);
            });
        }

        @EventHandler
        public void onDrag(InventoryDragEvent event) {
            if (inventory.top(event.getView()).getHolder() instanceof StationMenu) event.setCancelled(true);
        }
    }
}
