package at.esoren.vystormrails;

import at.esoren.vystormrails.blocks.CartBlocks;
import at.esoren.vystormrails.signs.RailSign;
import at.esoren.vystormrails.trains.Trains;
import static at.esoren.vystormrails.BugFixTest.*;
import static at.esoren.vystormrails.RailsFlags.Key.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import Vystorm.vystorm_core.compat.CompatInterface;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.entity.minecart.RideableMinecart;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.vehicle.*;
import org.bukkit.inventory.*;
import org.bukkit.persistence.*;
import org.junit.jupiter.api.Test;

class RailsFlagsTest {
    private final RailsFlags deny = mock(RailsFlags.class);
    private final Location at = new Location(null, 12, 64, 34);

    private RailsPlugin plugin() throws Exception {
        RailsPlugin plugin = mock(RailsPlugin.class, CALLS_REAL_METHODS);
        field(plugin, "flags", deny);
        return plugin;
    }

    @Test void missingCapabilityNeedsNoRegistry() {
        RailsFlags flags = RailsFlags.create(false, null, null, null);
        for (var key : RailsFlags.Key.values()) {
            assertTrue(flags.allowed(key, at));
            assertTrue(flags.allowed(key, null, at));
            assertTrue(flags.allowedOrTell(key, null, at));
        }
    }

    @Test void supportedCoreRegistersEveryIdWithItsKindAndLocalizedReferences() {
        var core = mock(Vystorm.vystorm_core.API.class, RETURNS_DEEP_STUBS);
        var registry = core.area().flags();
        var owner = mock(org.bukkit.plugin.Plugin.class);
        var lang = mock(Vystorm.vystorm_core.lang.Lang.class);
        when(lang.ref(anyString())).thenAnswer(call -> "ref:" + call.getArgument(0));
        var flags = RailsFlags.create(true, core, owner, lang);
        assertNotSame(RailsFlags.NONE, flags);
        for (var key : RailsFlags.Key.values()) {
            var kind = Set.of(TRAINS, CART_RETURN, FARES).contains(key)
                    ? Vystorm.vystorm_core.region.AreaFlag.Kind.PLAYER : Vystorm.vystorm_core.region.AreaFlag.Kind.WORLD;
            String label = "ref:area-flag." + key.id();
            verify(registry).register(owner, key.id(), kind, label, label + "-desc");
        }
        verifyNoMoreInteractions(registry);
    }

    @Test void everyLanguageHasExactlyTheRegisteredKeys() throws Exception {
        Set<String> keys = new HashSet<>();
        for (var key : RailsFlags.Key.values()) {
            keys.add(key.id());
            keys.add(key.id() + "-desc");
        }
        try (var files = Files.list(Path.of("src/main/resources/lang"))) {
            for (Path file : files.toList()) {
                var section = YamlConfiguration.loadConfiguration(file.toFile()).getConfigurationSection("area-flag");
                assertNotNull(section, file.toString());
                assertEquals(keys, section.getKeys(false), file.toString());
                for (String key : keys) assertFalse(section.getString(key).isBlank());
            }
        }
    }

    @Test void deniedJumpBlockDoesNotLaunch() throws Exception {
        var blocks = new CartBlocks(new CompatInterface() {}, deny);
        field(blocks, "jumpBlock", Material.SLIME_BLOCK);
        Block rail = mock(Block.class), support = mock(Block.class);
        when(rail.getRelative(BlockFace.DOWN)).thenReturn(support);
        when(support.getType()).thenReturn(Material.SLIME_BLOCK);
        when(support.getLocation()).thenReturn(at);
        assertFalse(blocks.launches(rail));
        verify(deny).allowed(CART_BLOCKS, at);
    }

    @Test void deniedRoutingSkipsJunctionSearch() throws Exception {
        RailsPlugin plugin = plugin();
        field(plugin, "routing", true);
        Minecart cart = mock(Minecart.class);
        doReturn("Farm").when(plugin).destination(cart);
        Block rail = mock(Block.class);
        when(rail.getLocation()).thenReturn(at);
        assertNull(call(new CartRouting(plugin), "autoRoute", new Class<?>[]{Minecart.class, Block.class, BlockFace.class}, cart, rail, BlockFace.EAST));
        verify(deny).allowed(RAIL_ROUTING, at);
        verify(rail, never()).getWorld();
    }

    @Test void deniedSpeedBlockAndBrakeKeepTheCartsOwnSpeed() throws Exception {
        RailsPlugin plugin = plugin();
        field(plugin, "blockSpeeds", Map.of(Material.GOLD_BLOCK, 1.2));
        field(plugin, "cap", 2.0);
        field(plugin, "slowBeforeCurves", true);
        Block rail = mock(Block.class), below = mock(Block.class);
        when(rail.getRelative(BlockFace.DOWN)).thenReturn(below);
        when(below.getType()).thenReturn(Material.GOLD_BLOCK);
        when(below.getLocation()).thenReturn(at);
        Location railAt = at.clone().add(0, 1, 0);
        when(rail.getLocation()).thenReturn(railAt);
        Minecart cart = mock(Minecart.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(cart.getPersistentDataContainer()).thenReturn(data);
        when(data.getOrDefault(null, PersistentDataType.DOUBLE, 0.0)).thenReturn(.6);
        assertEquals(.6, plugin.maxSpeed(cart, rail, BlockFace.EAST));
        verify(deny).allowed(RAIL_SPEED, at);
        verify(deny).allowed(RAIL_SPEED, railAt);
        verify(rail, never()).getBlockData();
    }

    @Test void deniedCollisionLeavesVanillaPickup() throws Exception {
        RailsPlugin plugin = plugin();
        Minecart cart = mock(Minecart.class);
        var event = mock(VehicleEntityCollisionEvent.class);
        when(event.getVehicle()).thenReturn(cart);
        when(cart.getLocation()).thenReturn(at);
        when(event.getEntity()).thenReturn(mock(LivingEntity.class));
        plugin.onCollide(event);
        verify(deny).allowed(CART_COLLISIONS, at);
        verify(event, never()).setPickupCancelled(anyBoolean());
    }

    @Test void deniedBreakReturnLeavesTheCartToVanilla() throws Exception {
        RailsPlugin plugin = plugin();
        field(plugin, "returnOnBreak", true);
        RideableMinecart cart = mock(RideableMinecart.class);
        Player player = mock(Player.class);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.hasPermission("vystormrails.use")).thenReturn(true);
        when(cart.getLocation()).thenReturn(at);
        var event = new VehicleDestroyEvent(cart, player);
        plugin.onDestroy(event);
        verify(deny).allowedOrTell(CART_RETURN, player, at);
        assertFalse(event.isCancelled());
        verify(cart, never()).remove();
    }

    @Test void deniedCouplingLeavesClickAndSelectionUntouched() throws Exception {
        var owner = mock(org.bukkit.plugin.Plugin.class);
        when(owner.namespace()).thenReturn("vystormrails");
        var trains = new Trains(owner, null, deny);
        Set<Material> couplers = field(trains, "couplers");
        couplers.add(Material.STICK);
        Minecart cart = mock(Minecart.class);
        when(cart.getLocation()).thenReturn(at);
        Player player = mock(Player.class);
        var inventory = mock(PlayerInventory.class);
        var item = mock(ItemStack.class);
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getItemInMainHand()).thenReturn(item);
        when(item.getType()).thenReturn(Material.STICK);
        var event = new PlayerInteractEntityEvent(player, cart, EquipmentSlot.HAND);
        trains.onInteract(event);
        verify(deny).allowedOrTell(TRAINS, player, at);
        assertFalse(event.isCancelled());
        assertTrue(((Map<?, ?>) field(trains, "selected")).isEmpty());
    }

    @Test void deniedFreightStopDoesNotTouchEitherInventoryOrHoldCart() throws Exception {
        RailsPlugin plugin = plugin();
        field(plugin, "holds", new HashMap<>());
        doReturn(true).when(plugin).freightEnabled();
        Block rail = mock(Block.class);
        when(rail.getLocation()).thenReturn(at);
        StorageMinecart cart = mock(StorageMinecart.class);
        RailSign sign = RailSign.parse("[rails]", new String[]{"[rails]", "freight", "both", "3"});
        call(new CartRouting(plugin), "act", new Class<?>[]{Minecart.class, Block.class, RailSign.class, BlockFace.class}, cart, rail, sign, BlockFace.EAST);
        verify(deny).allowed(FREIGHT, at);
        verify(cart, never()).getInventory();
        verify(cart, never()).setVelocity(any());
        verify(rail, never()).getRelative(any(BlockFace.class));
    }
}
