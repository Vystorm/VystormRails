package at.esoren.vystormrails.menu;

import at.esoren.vystormrails.RailsPlugin;
import Vystorm.vystorm_core.compat.InventoryCompatInterface;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** Searchable chest directory, also used to choose the next stop of a line. Server thread only. Internal, not API. */
public final class StationPicker implements InventoryHolder {
    private static final int SIZE = 45;
    private final RailsPlugin plugin;
    private final Player player;
    private final UUID world;
    private final List<String> candidates;
    private final BiConsumer<String, Runnable> choice;
    private final Runnable back;
    private final Inventory inventory;
    private List<String> matches;
    private int page;
    private String query = "";

    /** Internal, not API. */
    public StationPicker(RailsPlugin plugin, Player player, List<String> candidates, BiConsumer<String, Runnable> choice, Runnable back) {
        this.plugin = plugin;
        this.player = player;
        this.world = player.getWorld().getUID();
        this.candidates = candidates.stream().filter(s -> !s.isBlank()).distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        this.choice = choice;
        this.back = back;
        inventory = plugin.core().compat().platform().createInventory(this, 54, plugin.lang().component(player, "panel-stations"));
    }

    static void directory(RailsPlugin plugin, Player player, List<String> names, Runnable back) {
        new StationPicker(plugin, player, names, (name, resume) -> StationMenu.open(plugin, player, name, resume), back).open();
    }

    @Override public Inventory getInventory() { return inventory; }

    /** Internal, not API. */
    public void open() {
        if (!valid()) return;
        matches = candidates.stream().filter(s -> s.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))).toList();
        int pages = Math.max(1, Math.ceilDiv(matches.size(), SIZE));
        page = Math.clamp(page, 0, pages - 1);
        inventory.clear();
        for (int i = page * SIZE; i < Math.min(matches.size(), (page + 1) * SIZE); i++)
            button(i % SIZE, Material.BELL, "map-station", "station", matches.get(i));
        button(45, Material.COMPASS, "panel-back");
        if (page > 0) button(46, Material.ARROW, "rails-prev");
        button(48, Material.SPYGLASS, "panel-search");
        button(49, Material.PAPER, "rails-page", "page", page + 1, "pages", pages);
        if (page + 1 < pages) button(52, Material.ARROW, "rails-next");
        player.openInventory(inventory);
    }

    private boolean valid() {
        return player.isOnline() && world.equals(player.getWorld().getUID()) && player.hasPermission("vystormrails.use");
    }

    private void button(int slot, Material material, String key, Object... args) {
        ItemStack item = new ItemStack(material);
        var platform = plugin.core().compat().platform();
        platform.editMeta(item, meta -> platform.displayName(meta, plugin.lang().component(player, key, args)));
        inventory.setItem(slot, item);
    }

    private void click(int slot) {
        if (slot < SIZE) {
            int index = page * SIZE + slot;
            if (index >= matches.size()) return;
            String name = matches.get(index);
            if (plugin.favoriteStation(player, name) == null) plugin.lang().send(player, "favorites-missing");
            else choice.accept(name, this::open);
        } else if (slot == 45) back.run();
        else if (slot == 46 || slot == 52) { page += slot == 46 ? -1 : 1; open(); }
        else if (slot == 48) plugin.core().dialogs().prompt(plugin.owner, player, plugin.lang().plain(player, "panel-search"),
                plugin.lang().plain(player, "panel-search"), query, text -> { query = text.strip(); page = 0; open(); }, this::open, p -> valid());
    }

    /** Internal, not API. */
    public static final class Clicks implements Listener {
        private final InventoryCompatInterface inventory;

        /** Internal, not API. */
        public Clicks(InventoryCompatInterface inventory) { this.inventory = inventory; }

        @EventHandler public void click(InventoryClickEvent event) {
            Inventory top = inventory.top(event.getView());
            if (!(top.getHolder() instanceof StationPicker menu)) return;
            event.setCancelled(true);
            int slot = event.getRawSlot();
            if (event.getWhoClicked() != menu.player || slot < 0 || slot >= top.getSize() || top.getItem(slot) == null) return;
            menu.plugin.nextTick(menu.player, () -> {
                if (menu.valid() && top.getViewers().contains(menu.player)) menu.click(slot);
            });
        }
        @EventHandler public void drag(InventoryDragEvent event) {
            if (inventory.top(event.getView()).getHolder() instanceof StationPicker) event.setCancelled(true);
        }
    }
}
