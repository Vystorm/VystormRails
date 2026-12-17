package at.esoren.vystormrails.menu;

import at.esoren.vystormrails.RailSwitches;
import at.esoren.vystormrails.RailsPlugin;
import Vystorm.vystorm_core._uiMethods.menu.MenuCategory;
import Vystorm.vystorm_core.panel.PanelOpenResult;
import Vystorm.vystorm_core.panel.PanelSpec;
import Vystorm.vystorm_core.panel.Panels;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/**
 * Loaded only after the Core capability guard, keeping panel types out of the plugin's entry points.
 * Server thread only. Internal, not API.
 */
public final class RailsPanels {
    private final RailsPlugin plugin;
    private final Panels panels;
    private final RailsPanel network, favorites;

    /** Internal, not API. */
    public RailsPanels(RailsPlugin plugin) {
        this.plugin = plugin;
        panels = plugin.core().gui().panels().of(plugin.owner);
        network = new RailsPanel(plugin, false);
        favorites = new RailsPanel(plugin, true);
    }

    /** Internal, not API. */
    public void register() {
        try {
            panels.register(RailsPanel.FAVORITES, PanelSpec.builder(plugin.lang().ref("favorites-title"))
                    .access(p -> allowed(p) && RailSwitches.on(plugin.getConfig(), RailSwitches.FAVORITES)).dialogFallback(true).render(favorites::render).fallback(p -> FavoritesMenu.open(plugin, p)).build());
            panels.register(RailsPanel.NETWORK, PanelSpec.builder(plugin.lang().ref("menu-rails"))
                    .access(this::allowed).dialogFallback(true).render(network::render)
                    .menu(MenuCategory.WORLD, Material.MINECART, plugin.lang().ref("menu-rails-desc"))
                    .fallback(p -> NetworkMenu.open(plugin, p)).build());
        } catch (RuntimeException failure) {
            try { panels.unregister(RailsPanel.NETWORK); panels.unregister(RailsPanel.FAVORITES); }
            catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** map.enabled (1.21.0): the network panel and its main-menu entry disappear while it is off. */
    private boolean allowed(Player player) { return plugin.isEnabled() && player.hasPermission("vystormrails.use") && RailSwitches.on(plugin.getConfig(), RailSwitches.MAP); }

    /** Internal, not API. */
    public boolean open(Player player, boolean favorites) {
        return panels.open(player, favorites ? RailsPanel.FAVORITES : RailsPanel.NETWORK) != PanelOpenResult.NONE;
    }

    /** Internal, not API. */
    public void stations(Player player) {
        network.forget(player.getUniqueId());
        plugin.openNetwork(player);
    }

    /** Internal, not API. */
    public void forget(UUID player) { network.forget(player); favorites.forget(player); }
    /** Internal, not API. */
    public void close() {
        network.clear(); favorites.clear();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            panels.close(player, RailsPanel.NETWORK);
            panels.close(player, RailsPanel.FAVORITES);
        }
        panels.unregister(RailsPanel.NETWORK);
        panels.unregister(RailsPanel.FAVORITES);
    }
}
