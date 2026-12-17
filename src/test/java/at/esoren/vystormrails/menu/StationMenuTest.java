package at.esoren.vystormrails.menu;

import at.esoren.vystormrails.RailsPlugin;
import at.esoren.vystormrails.TestCore;
import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.network.Network;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static at.esoren.vystormrails.BugFixTest.*;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class StationMenuTest {
    @Test void searchableDirectoryPagesAndSelectsCurrentStation() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class));
        var core = plugin.core();
        var dialogs = mock(Vystorm.vystorm_core._uiMethods.dialog.DialogInterface.class);
        when(core.dialogs()).thenReturn(dialogs);
        var compat = core.compat();
        var platform = mock(Vystorm.vystorm_core.compat.PlatformCompatInterface.class);
        doReturn(platform).when(compat).platform();
        var lang = RailsPanelTest.lang();
        when(plugin.lang()).thenReturn(lang);
        var inventory = mock(Inventory.class);
        when(platform.createInventory(any(), eq(54), any(net.kyori.adventure.text.Component.class))).thenReturn(inventory);
        World world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        Player player = mock(Player.class);
        when(player.getWorld()).thenReturn(world);
        when(player.isOnline()).thenReturn(true);
        when(player.locale()).thenReturn(java.util.Locale.US);
        when(player.hasPermission("vystormrails.use")).thenReturn(true);
        List<String> names = IntStream.range(0, 50).mapToObj(i -> "Stop " + (100 + i)).toList();
        var selected = new java.util.ArrayList<String>();
        var picker = new StationPicker(plugin, player, names, (name, resume) -> selected.add(name), () -> {});
        try (var items = mockConstruction(ItemStack.class)) {
            picker.open();
            call(picker, "click", new Class<?>[]{int.class}, 52);
            when(plugin.favoriteStation(player, "Stop 145")).thenReturn(new Network.Station("Stop 145", 0, 64, 0));
            call(picker, "click", new Class<?>[]{int.class}, 0);
            assertEquals(List.of("Stop 145"), selected);
            call(picker, "click", new Class<?>[]{int.class}, 48);
            @SuppressWarnings("unchecked")
            var query = (org.mockito.ArgumentCaptor<java.util.function.Consumer<String>>) (org.mockito.ArgumentCaptor<?>)
                    org.mockito.ArgumentCaptor.forClass(java.util.function.Consumer.class);
            verify(dialogs).prompt(any(), eq(player), any(), any(), eq(""), query.capture(), any(), any());
            query.getValue().accept("OP 107");
            when(plugin.favoriteStation(player, "Stop 107")).thenReturn(new Network.Station("Stop 107", 0, 64, 0));
            call(picker, "click", new Class<?>[]{int.class}, 0);
            assertEquals(List.of("Stop 145", "Stop 107"), selected);
        }
    }

    @Test void boardPagesRouteActionsAndReturnToCaller() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class));
        var lang = mock(Vystorm.vystorm_core.lang.Lang.class);
        when(plugin.lang()).thenReturn(lang);
        World world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        Player player = mock(Player.class);
        when(player.getWorld()).thenReturn(world);
        when(player.hasPermission("vystormrails.ticket")).thenReturn(true);
        List<TrainLines.Departure> rows = IntStream.range(0, 10)
                .mapToObj(i -> new TrainLines.Departure("line" + i, i, "Port")).toList();
        when(plugin.board(player, "Mine")).thenReturn(new RailsPanel.Board(rows, true, null, "50", 0));
        var ctor = StationMenu.class.getDeclaredConstructor(RailsPlugin.class, Player.class, String.class);
        ctor.setAccessible(true);
        var menu = ctor.newInstance(plugin, player, "Mine");
        var back = mock(Runnable.class);
        field(menu, "back", back);
        field(menu, "inventory", mock(Inventory.class));
        try (var items = mockConstruction(ItemStack.class)) {
            menu.click(player, 21);
            verify(lang).component(player, "rails-page", "page", 2, "pages", 2);
            verify(lang).component(player, "line-departure", "line", "line9", "seconds", "9", "next", "Port");
            menu.click(player, 19);
            verify(lang).component(player, "rails-page", "page", 1, "pages", 2);
            menu.click(player, 23);
            verify(plugin).favorite(player, "Mine");
            menu.click(player, 22);
            verify(plugin).confirmTicket(eq(player), any());
            verify(plugin, never()).ticket(player, true);
            assertFalse(menu.click(player, 18));
            verify(back).run();
        }
    }
}
