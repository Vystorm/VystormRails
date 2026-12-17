package at.esoren.vystormrails.lines;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Line carts keep their chunks loaded (1.27.0) and get them back after a restart. */
class LineChunksTest {
    private static final UUID W = new UUID(1, 1);

    @Test void aStandingCartKeepsOnlyItsOwnChunk() {
        assertEquals(Set.of(new LineChunks.Spot(W, 0, 0)), LineChunks.wanted(List.of(List.of(new LineChunks.Car(W, 5, 5, 0, 0))), 16));
    }

    @Test void aMovingCartAlsoKeepsTheChunkItHeadsInto() {
        Set<LineChunks.Spot> spots = LineChunks.wanted(List.of(List.of(new LineChunks.Car(W, 14, 5, 0.6, 0))), 16);
        assertEquals(Set.of(new LineChunks.Spot(W, 0, 0), new LineChunks.Spot(W, 1, 0)), spots);
        Set<LineChunks.Spot> west = LineChunks.wanted(List.of(List.of(new LineChunks.Car(W, 2, -3, -0.4, 0))), 16);
        assertEquals(Set.of(new LineChunks.Spot(W, 0, -1), new LineChunks.Spot(W, -1, -1)), west);
    }

    @Test void everyCartOfATrainCountsAndTheCapCountsTrains() {
        List<LineChunks.Car> train = List.of(new LineChunks.Car(W, 5, 5, 0, 0), new LineChunks.Car(W, 40, 5, 0, 0));
        List<LineChunks.Car> other = List.of(new LineChunks.Car(W, 500, 5, 0, 0));
        assertEquals(2, LineChunks.wanted(List.of(train, other), 1).size(), "only the first train is served");
        assertEquals(3, LineChunks.wanted(List.of(train, other), 2).size());
    }

    @Test void ticketsFollowTheCartsAndSurviveARestartThroughTheFile(@TempDir Path dir) throws Exception {
        World world = mock(World.class);
        Server server = mock(Server.class); when(server.getWorld(W)).thenReturn(world);
        Plugin owner = mock(Plugin.class); when(owner.getServer()).thenReturn(server);
        Path file = dir.resolve("kept-chunks.yml");
        var files = mock(Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.class);
        doAnswer(call -> { Files.write((Path) call.getArgument(0), (byte[]) call.getArgument(1)); return null; }).when(files).write(any(Path.class), any(byte[].class));
        LineChunks chunks = new LineChunks(owner, file, files, Logger.getAnonymousLogger());

        Set<LineChunks.Spot> save = chunks.update(Set.of(new LineChunks.Spot(W, 0, 0), new LineChunks.Spot(W, 1, 0)), 1_000);
        verify(world).addPluginChunkTicket(0, 0, owner); verify(world).addPluginChunkTicket(1, 0, owner);
        assertNotNull(save);
        chunks.write(LineChunks.encode(save));
        assertNull(chunks.update(Set.of(new LineChunks.Spot(W, 0, 0), new LineChunks.Spot(W, 1, 0)), 2_000), "nothing changed, nothing to write");

        chunks.update(Set.of(new LineChunks.Spot(W, 1, 0), new LineChunks.Spot(W, 2, 0)), 3_000);
        verify(world).removePluginChunkTicket(0, 0, owner); verify(world).addPluginChunkTicket(2, 0, owner);
        chunks.write(LineChunks.encode(Set.of(new LineChunks.Spot(W, 1, 0), new LineChunks.Spot(W, 2, 0))));
        assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains(W + " 2 0"));

        World after = mock(World.class); when(server.getWorld(W)).thenReturn(after);
        LineChunks restarted = new LineChunks(owner, file, files, Logger.getAnonymousLogger());
        restarted.restore(10_000);
        verify(after).addPluginChunkTicket(1, 0, owner); verify(after).addPluginChunkTicket(2, 0, owner);
        assertNull(restarted.update(Set.of(), 20_000), "within the grace time the restored chunks stay and the file is kept");
        verify(after, never()).removePluginChunkTicket(anyInt(), anyInt(), any());
        assertNotNull(restarted.update(Set.of(), 10_000 + LineChunks.GRACE_MILLIS), "no line cart came back: let go");
        verify(after).removePluginChunkTicket(1, 0, owner); verify(after).removePluginChunkTicket(2, 0, owner);
        assertEquals(0, restarted.held());
    }
}
