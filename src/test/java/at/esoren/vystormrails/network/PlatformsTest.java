package at.esoren.vystormrails.network;

import at.esoren.vystormrails.RailsFlags;
import at.esoren.vystormrails.RailsPlugin;
import at.esoren.vystormrails.SoundRegistryTestSupport;
import at.esoren.vystormrails.StationHolds;
import at.esoren.vystormrails.TestCore;
import static at.esoren.vystormrails.BugFixTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Minecart;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

/** Free platforms (1.27.0): a cart waits while another one stands at the station it heads for. */
class PlatformsTest {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
    private static final long MINE = Network.pack(10, 64, 0), PORT = Network.pack(50, 64, 0);

    @Test void givenAnotherCartAtTheTargetPlatform_whenTheStopIsOver_thenTheCartWaits() {
        assertTrue(Platforms.mustWait(B, MINE, Map.of(A, MINE, B, PORT), Map.of(), Set.of(B), 0, 60_000));
    }

    @Test void givenAFreeTargetPlatform_whenTheStopIsOver_thenTheCartLeaves() {
        assertFalse(Platforms.mustWait(B, MINE, Map.of(A, PORT, B, Network.pack(90, 64, 0)), Map.of(), Set.of(B), 0, 60_000));
    }

    @Test void givenOnlyTheCartsOwnTrainAtTheTarget_thenItLeaves() {
        assertFalse(Platforms.mustWait(B, MINE, Map.of(A, MINE, B, PORT), Map.of(), Set.of(A, B), 0, 60_000));
    }

    @Test void givenTheLongestWaitIsOver_thenTheCartLeavesAnyway() {
        assertFalse(Platforms.mustWait(B, MINE, Map.of(A, MINE, B, PORT), Map.of(), Set.of(B), 60_000, 60_000));
    }

    @Test void givenTwoCartsWaitingForEachOther_thenExactlyOneLeaves() {
        Map<UUID, Long> standing = Map.of(A, MINE, B, PORT), heading = Map.of(A, PORT, B, MINE);
        boolean aWaits = Platforms.mustWait(A, PORT, standing, heading, Set.of(A), 0, 60_000);
        boolean bWaits = Platforms.mustWait(B, MINE, standing, heading, Set.of(B), 0, 60_000);
        assertNotEquals(aWaits, bWaits, "a deadlock must be broken by one side");
        assertFalse(aWaits, "the smaller id leaves first");
    }

    @Test void givenAThirdCartAtTheTarget_thenTheDeadlockRuleDoesNotLetItThrough() {
        Map<UUID, Long> standing = Map.of(A, MINE, B, PORT, C, PORT);
        assertTrue(Platforms.mustWait(A, PORT, standing, Map.of(B, MINE), Set.of(A), 0, 60_000), "C still stands at PORT");
    }

    @Test void givenTheTargetIsTheCartsOwnPlatformOrUnknown_thenItNeverWaits() {
        assertFalse(Platforms.mustWait(A, MINE, Map.of(A, MINE, B, MINE), Map.of(), Set.of(A), 0, 60_000));
        assertFalse(Platforms.mustWait(A, null, Map.of(A, PORT, B, MINE), Map.of(), Set.of(A), 0, 60_000));
    }

    @Test void standingAtUsesTheRailBlockOfACentredCart() {
        assertEquals(MINE, RailsPlugin.standingAt(new Location(null, 10.5, 64.0625, 0.5)));
        assertEquals(MINE, RailsPlugin.standingAt(new Location(null, 10.5, 63.995, 0.5)));
    }

    /** The real tick: B's stop is over but A stands at Mine, B's next station; B leaves once A has gone. */
    @Test void givenTheRealHoldTick_whenThePlatformFrees_thenTheWaitingCartLeaves() throws Exception {
        SoundRegistryTestSupport.initialize();
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        World world = mock(World.class);
        Network network = new Network();
        network.station(new Network.Station("Mine", 10, 64, 0));
        network.station(new Network.Station("Port", 50, 64, 0));
        doReturn(network).when(plugin).network(world);
        Minecart a = cart(A, world, new Location(world, 10.5, 64.0625, 0.5)), b = cart(B, world, new Location(world, 50.5, 64.0625, 0.5));
        Server server = mock(Server.class); doReturn(server).when(plugin).getServer();
        when(server.getEntity(A)).thenReturn(a); when(server.getEntity(B)).thenReturn(b);
        doReturn("Mine").when(plugin).destination(b);
        doReturn("Port").when(plugin).destination(a);
        field(plugin, "flags", mock(RailsFlags.class, CALLS_REAL_METHODS));
        field(plugin, "platformWaits", new HashMap<UUID, long[]>());
        field(plugin, "waitForPlatform", true); field(plugin, "platformWaitMillis", 60_000L);
        field(plugin, "defaultSpeed", .4); field(plugin, "cap", 1.5);
        Map<UUID, Object> holds = new HashMap<>();
        field(plugin, "holds", holds);
        holds.put(A, hold(System.currentTimeMillis() + 600_000, BlockFace.EAST, "Mine"));
        holds.put(B, hold(System.currentTimeMillis() - 1, BlockFace.WEST, "Port"));

        call(new StationHolds(plugin), "tickHolds", new Class<?>[0]);
        assertTrue(holds.containsKey(B), "B waits while A stands at Mine");
        verify(b, never()).setVelocity(argThat((Vector v) -> v.lengthSquared() > 0));

        holds.remove(A);
        call(new StationHolds(plugin), "tickHolds", new Class<?>[0]);
        assertFalse(holds.containsKey(B), "B leaves once Mine is free");
        verify(b).setVelocity(argThat((Vector v) -> v.lengthSquared() > 0));
    }

    private static Minecart cart(UUID id, World world, Location at) {
        Minecart cart = mock(Minecart.class);
        when(cart.getUniqueId()).thenReturn(id); when(cart.getWorld()).thenReturn(world); when(cart.isValid()).thenReturn(true);
        when(cart.getLocation()).thenReturn(at); when(cart.getMaxSpeed()).thenReturn(.4);
        when(cart.getPassengers()).thenReturn(List.of());
        when(cart.getPersistentDataContainer()).thenReturn(mock(org.bukkit.persistence.PersistentDataContainer.class));
        return cart;
    }

    /** A RailsPlugin.Hold record (private): until, direction, speed, station. */
    private static Object hold(long until, BlockFace direction, String station) {
        try {
            Class<?> type = Class.forName("at.esoren.vystormrails.RailsPlugin$Hold");
            var ctor = type.getDeclaredConstructor(long.class, BlockFace.class, double.class, String.class);
            ctor.setAccessible(true);
            return ctor.newInstance(until, direction, .4, station);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
}
