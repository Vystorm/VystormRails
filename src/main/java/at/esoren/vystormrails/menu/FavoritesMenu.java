package at.esoren.vystormrails.menu;

import at.esoren.vystormrails.RailSwitches;
import at.esoren.vystormrails.RailsPlugin;
import at.esoren.vystormrails.network.Favorites;
import at.esoren.vystormrails.network.Network;
import Vystorm.vystorm_core.compat.InventoryCompatInterface;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * Snapshot of one player's favorites; clicks recheck world, permission and station availability.
 * Server thread only. Internal, not API.
 */
public final class FavoritesMenu implements InventoryHolder {
    private final RailsPlugin plugin;
    private final UUID owner, world;
    private List<String> names;
    private Inventory inventory;
    private int page;

    private FavoritesMenu(RailsPlugin plugin, Player player) {
        this.plugin = plugin;
        owner = player.getUniqueId();
        world = player.getWorld().getUID();
    }

    @Override public Inventory getInventory() { return inventory; }

    /** Internal, not API. */
    public static void open(RailsPlugin plugin, Player player) {
        FavoritesMenu menu = new FavoritesMenu(plugin, player);
        menu.inventory = plugin.core().compat().platform().createInventory(menu, 54, plugin.lang().component(player, "favorites-title"));
        menu.render(player);
        player.openInventory(menu.inventory);
    }

    private void render(Player player) {
        names = Favorites.read(player, world);
        inventory.clear();
        page = Math.clamp(page, 0, Math.max(0, (names.size() - 1) / 45));
        for (int slot = 0; slot < Math.min(45, names.size() - page * 45); slot++) {
            String name = names.get(page * 45 + slot);
            var at = player.getLocation();
            Network.Station station = plugin.network(player.getWorld()).nearest(name, at.getBlockX(), at.getBlockZ());
            boolean known = station != null;
            ItemStack item = new ItemStack(known ? Material.BELL : Material.BARRIER);
            plugin.core().compat().platform().editMeta(item, meta -> {
                plugin.core().compat().platform().displayName(meta, plugin.lang().component(player, "map-station", "station", name));
                var lore = new java.util.ArrayList<net.kyori.adventure.text.Component>();
                if (known) lore.add(plugin.lang().component(player, "favorites-location",
                        "distance", Integer.toString(Network.distance(station, at.getBlockX(), at.getBlockZ())),
                        "x", Integer.toString(station.x()), "y", Integer.toString(station.y()), "z", Integer.toString(station.z())));
                lore.add(plugin.lang().component(player, known ? "map-station-click" : "favorites-missing"));
                lore.add(plugin.lang().component(player, "favorites-remove"));
                plugin.core().compat().platform().lore(meta, lore);
            });
            inventory.setItem(slot, item);
        }
        button(player, 45, Material.COMPASS, "map-title");
        button(player, 47, Material.BOOK, "panel-stations");
        button(player, 49, Material.COMPASS, "rails-hub");
        if (page > 0) button(player, 52, Material.ARROW, "rails-prev");
        if ((page + 1) * 45 < names.size()) button(player, 53, Material.ARROW, "rails-next");
        if (names.isEmpty()) {
            ItemStack item = new ItemStack(Material.PAPER);
            plugin.core().compat().platform().editMeta(item, meta -> plugin.core().compat().platform().displayName(meta, plugin.lang().component(player, "favorites-empty")));
            inventory.setItem(22, item);
        }
    }

    private void button(Player player, int slot, Material material, String key) {
        ItemStack item = new ItemStack(material);
        var platform = plugin.core().compat().platform();
        platform.editMeta(item, meta -> platform.displayName(meta, plugin.lang().component(player, key)));
        inventory.setItem(slot, item);
    }

    void select(Player player, int slot, boolean remove) {
        if (!owner.equals(player.getUniqueId()) || !world.equals(player.getWorld().getUID()) || !player.hasPermission("vystormrails.use")) return;
        if (slot == 45) { plugin.openNetwork(player); return; }
        if (slot == 47 || (slot == 22 && names.isEmpty())) {
            StationPicker.directory(plugin, player, plugin.stationNames(player), () -> plugin.openFavorites(player)); return;
        }
        if (slot == 49) { plugin.playerCommand(player, "vmenu"); return; }
        if (slot == 52 || slot == 53) { page += slot == 52 ? -1 : 1; render(player); return; }
        if (slot < 0 || slot >= 45 || page * 45 + slot >= names.size()) return;
        String name = names.get(page * 45 + slot);
        List<String> saved = Favorites.read(player, world);
        if (!saved.contains(name)) return;
        if (remove) {
            Runnable back = () -> plugin.openFavorites(player);
            plugin.core().dialogs().confirm(plugin.owner, player, plugin.lang().plain(player, "panel-remove"),
                    plugin.lang().plain(player, "panel-remove-confirm", "station", name), () -> {
                        if (!world.equals(player.getWorld().getUID()) || !player.hasPermission("vystormrails.use")) return;
                        List<String> current = Favorites.read(player, world);
                        if (current.remove(name)) {
                            Favorites.save(player, world, current);
                            plugin.lang().send(player, "favorites-removed", "station", name);
                        }
                        back.run();
                    }, back, p -> p.isOnline() && world.equals(p.getWorld().getUID()) && p.hasPermission("vystormrails.use")
                            && RailSwitches.on(plugin.getConfig(), RailSwitches.FAVORITES));
        } else {
            Network.Station station = plugin.favoriteStation(player, name);
            if (station == null) {
                plugin.lang().send(player, "favorites-missing");
                return;
            }
            plugin.setDestination(player, station.name());
        }
    }

    /** Internal, not API. */
    public static final class Clicks implements Listener {
        private final InventoryCompatInterface inventory;

        /** Internal, not API. */
        public Clicks(InventoryCompatInterface inventory) { this.inventory = inventory; }

        @EventHandler public void onClick(InventoryClickEvent event) {
            if (!(inventory.top(event.getView()).getHolder() instanceof FavoritesMenu menu)) return;
            event.setCancelled(true);
            if (event.getClickedInventory() != inventory.top(event.getView()) || !(event.getWhoClicked() instanceof Player player)) return;
            if (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
            int slot = event.getSlot();
            boolean right = event.getClick() == ClickType.RIGHT;
            menu.plugin.nextTick(player, () -> {
                if (menu.inventory.getViewers().contains(player) && menu.inventory.getItem(slot) != null)
                    menu.select(player, slot, right);
            });
        }

        @EventHandler public void onDrag(InventoryDragEvent event) {
            if (inventory.top(event.getView()).getHolder() instanceof FavoritesMenu) event.setCancelled(true);
        }
    }
}
