package at.esoren.vystormrails.lines;

import at.esoren.vystormrails.RailsPlugin;
import at.esoren.vystormrails.TestCore;
import at.esoren.vystormrails.menu.RailsPanelTest;
import at.esoren.vystormrails.menu.StationPicker;
import Vystorm.vystorm_core.compat.dialog.DialogRequest;
import Vystorm.vystorm_core.compat.dialog.DialogResponseView;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LineEditorTest {
    @Test @SuppressWarnings("unchecked")
    void validatesStopsAndSavesThroughCommandOnlyAfterPreview() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class));
        Player p = mock(Player.class);
        World world = mock(World.class);
        when(p.getWorld()).thenReturn(world);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(p.isOnline()).thenReturn(true);
        when(p.hasPermission(anyString())).thenReturn(true);
        var lines = mock(TrainLines.class);
        when(plugin.activeLines()).thenReturn(lines);
        when(plugin.stationNames(p)).thenReturn(List.of("Old Harbor", "Mine"));
        var lang = RailsPanelTest.lang();
        when(plugin.lang()).thenReturn(lang);
        when(p.locale()).thenReturn(java.util.Locale.US);
        var core = plugin.core();
        var dialogs = mock(Vystorm.vystorm_core._uiMethods.dialog.DialogInterface.class);
        when(core.dialogs()).thenReturn(dialogs);
        var view = new AtomicReference<DialogRequest>();
        doAnswer(i -> {view.set(i.getArgument(2)); return null;}).when(dialogs).open(any(), eq(p), any(DialogRequest.class));
        var submit = new AtomicReference<Consumer<String>>();
        doAnswer(i -> {submit.set(i.getArgument(5)); return null;}).when(dialogs)
                .prompt(any(), eq(p), anyString(), anyString(), anyString(), any(), any(), any());
        var pick = new AtomicReference<BiConsumer<String, Runnable>>();
        var response = mock(DialogResponseView.class);
        when(response.getText("id")).thenReturn("local");
        when(response.getText("cycle")).thenReturn("60");
        try (var pickers = mockConstruction(StationPicker.class, (mock, ctx) ->
                pick.set((BiConsumer<String, Runnable>) ctx.arguments().get(3)))) {
            new LineEditor(plugin, p).open();
            view.get().buttons().getFirst().action().accept(p, response);
            pick.get().accept("Old Harbor", () -> {});
            submit.get().accept("60");
            verify(lines, never()).command(any(), anyString());
            submit.get().accept("0");
            assertEquals(2, view.get().buttons().size());
            view.get().buttons().getFirst().action().accept(p, response);
            pick.get().accept("Mine", () -> {});
            submit.get().accept("30");
            assertTrue(view.get().body().getFirst().contents().toString().contains("Mine"));
            verify(lines, never()).command(any(), anyString());
            view.get().buttons().getLast().action().accept(p, response);
            verify(lines).command(p, "create local 60 Old Harbor @0 | Mine @30");
        }
    }
}
