package at.esoren.vystormrails;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.event.Listener;
import org.junit.jupiter.api.Test;

class LiteModeTest {
    @Test void enablesWithoutCoreAndRegistersLiteListener() throws Exception {
        URL classes = RailsBootstrap.class.getProtectionDomain().getCodeSource().getLocation();
        try (var loader = new URLClassLoader(new URL[] { classes }, getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("Vystorm.")) throw new ClassNotFoundException(name);
                if (name.startsWith("at.esoren.vystormrails.")) {
                    Class<?> type = findLoadedClass(name);
                    if (type == null) type = findClass(name);
                    if (resolve) resolveClass(type);
                    return type;
                }
                return super.loadClass(name, resolve);
            }
        }) {
            var description = new PluginDescriptionFile(getClass().getResourceAsStream("/plugin.yml"));
            assertTrue(description.getSoftDepend().contains("vystorm_core"));
            var main = loader.loadClass(description.getMain()).asSubclass(JavaPlugin.class);
            JavaPlugin plugin = mock(main, CALLS_REAL_METHODS);
            Server server = mock(Server.class);
            PluginManager manager = mock(PluginManager.class);
            doReturn(server).when(plugin).getServer();
            Logger logger = mock(Logger.class);
            doReturn(logger).when(plugin).getLogger();
            when(server.getPluginManager()).thenReturn(manager);
            plugin.onEnable();
            var registered = org.mockito.ArgumentCaptor.forClass(Listener.class);
            verify(manager).registerEvents(registered.capture(), same(plugin));
            verify(logger).info(LiteMode.MESSAGE);
            assertEquals(loader.loadClass("at.esoren.vystormrails.LiteMode"), registered.getValue().getClass());
            plugin.onDisable();
        }
    }

    @Test void checksCoreBeforeStartingFullMode() {
        Plugin owner = mock(Plugin.class);
        when(owner.getLogger()).thenReturn(Logger.getAnonymousLogger());
        PluginManager manager = mock(PluginManager.class);
        Plugin core = mock(Plugin.class);
        when(manager.getPlugin("vystorm_core")).thenReturn(core);
        when(core.isEnabled()).thenReturn(true);
        when(core.getDescription()).thenReturn(new PluginDescriptionFile("vystorm_core", "0.64.99", "Core"));
        assertTrue(RailsBootstrap.enableLiteIfNeeded(owner, manager));
        when(core.getDescription()).thenReturn(new PluginDescriptionFile("vystorm_core", "0.65.0", "Core"));
        assertFalse(RailsBootstrap.enableLiteIfNeeded(owner, manager));
        verify(manager).registerEvents(any(LiteMode.class), same(owner));
    }

    @Test void minimumCoreVersion() {
        assertFalse(RailsBootstrap.supported("0.64.99"));
        assertTrue(RailsBootstrap.supported("0.65.0"));
        assertTrue(RailsBootstrap.supported("0.100.0"));
        assertTrue(RailsBootstrap.supported("1.0"));
        assertFalse(RailsBootstrap.supported("unknown"));
    }

    @Test void movingCartUsesTheSupportAndBrakesWhenTheTrackCurves() {
        var world = mock(org.bukkit.World.class);
        var rail = mock(org.bukkit.block.Block.class);
        var support = mock(org.bukkit.block.Block.class);
        var data = mock(org.bukkit.block.data.Rail.class);
        when(world.getBlockAt(any(org.bukkit.Location.class))).thenReturn(rail);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(rail.getWorld()).thenReturn(world);
        when(rail.getType()).thenReturn(Material.RAIL);
        when(rail.getBlockData()).thenReturn(data);
        when(rail.getRelative(org.bukkit.block.BlockFace.DOWN)).thenReturn(support);
        when(rail.getRelative(org.bukkit.block.BlockFace.EAST)).thenReturn(rail);
        when(support.getType()).thenReturn(Material.DIAMOND_BLOCK);
        var cart = mock(org.bukkit.entity.Minecart.class);
        when(cart.getVelocity()).thenReturn(new org.bukkit.util.Vector(.3, 0, 0));
        var move = new org.bukkit.event.vehicle.VehicleMoveEvent(cart,
                new org.bukkit.Location(world, 0, 64, 0), new org.bukkit.Location(world, 1, 64, 0));
        var lite = new LiteMode();
        when(data.getShape()).thenReturn(org.bukkit.block.data.Rail.Shape.EAST_WEST);
        lite.onMove(move);
        verify(cart).setMaxSpeed(1.5);
        when(data.getShape()).thenReturn(org.bukkit.block.data.Rail.Shape.NORTH_EAST);
        lite.onMove(move);
        verify(cart).setMaxSpeed(.4);
        when(support.getType()).thenReturn(Material.SOUL_SOIL);
        lite.onMove(move);
        verify(cart).setMaxSpeed(.15);
    }

    @Test void onlyOperatorsReceiveTheJoinNotice() {
        var event = mock(org.bukkit.event.player.PlayerJoinEvent.class);
        var player = mock(org.bukkit.entity.Player.class);
        when(event.getPlayer()).thenReturn(player);
        var lite = new LiteMode();
        lite.onJoin(event);
        verify(player, never()).sendMessage(anyString());
        when(player.isOp()).thenReturn(true);
        lite.onJoin(event);
        verify(player).sendMessage(LiteMode.MESSAGE);
    }

    @Test void speedBlocksUseShippedLimits() {
        assertEquals(1.5, LiteMode.speed(Material.DIAMOND_BLOCK));
        assertEquals(1.2, LiteMode.speed(Material.GOLD_BLOCK));
        assertEquals(0.8, LiteMode.speed(Material.WEATHERED_CUT_COPPER));
        assertEquals(0.15, LiteMode.speed(Material.SOUL_SOIL));
        assertEquals(0.4, LiteMode.speed(Material.STONE));
    }
}
