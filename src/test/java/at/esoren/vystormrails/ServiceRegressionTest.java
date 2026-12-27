package at.esoren.vystormrails;

import at.esoren.vystormrails.blocks.CartBlocks;
import at.esoren.vystormrails.command.RailsCommand;
import at.esoren.vystormrails.fares.Fares;
import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.network.RailSurvey;
import at.esoren.vystormrails.network.StationNames;
import at.esoren.vystormrails.signs.Freight;
import at.esoren.vystormrails.signs.RailSign;
import at.esoren.vystormrails.trains.Trains;
import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static at.esoren.vystormrails.BugFixTest.*;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.persistence.PersistentDataContainer;
import java.util.UUID;

class ServiceRegressionTest {
    @Test void rejectedSaveLeavesLiveFareIntact(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("fares.yml");
        Fares fares = new Fares(file, AtomicFilesInterface.DEFAULT, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        fares.set("Pier", 5);
        Files.delete(file);
        Files.createDirectory(file);
        Files.createFile(file.resolve("occupied"));
        assertThrows(IOException.class, () -> fares.set("Pier", 9));
        assertEquals(5, fares.fare("Pier"));
    }

    @Test void stationNameCanStartWithDirection() {
        RailSign station = RailSign.parse("[rails]", new String[]{"[rails]", "station", "5", "name=West End"});
        assertEquals("West End", station.text());
        assertNull(station.direction());
    }

    @Test void worldFaresPreserveLegacyFallbackAndPunctuation(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("fares.yml");
        var storage = AtomicFilesInterface.DEFAULT;
        Fares fares = Fares.open(file, storage);
        var a = java.util.UUID.randomUUID();
        var b = java.util.UUID.randomUUID();
        fares.set("Dock.1", 3);
        fares.set(a, "Dock.1", 7);
        fares.set(a, "Dock_1", 0);
        Fares restored = Fares.open(file, storage);
        assertEquals(7, restored.fare(a, "DOCK.1"));
        assertEquals(0, restored.fare(a, "Dock_1"));
        assertEquals(3, restored.fare(b, "Dock.1"));
    }

    @Test void invalidFareLedgerStaysIntactUntilRepair(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("fares.yml");
        String invalid = "fares: []";
        Files.writeString(file, invalid);
        assertThrows(IOException.class, () -> Fares.open(file, AtomicFilesInterface.DEFAULT));
        assertEquals(invalid, Files.readString(file));
        Files.writeString(file, "fares: {pier: 8}");
        assertEquals(8, Fares.open(file, AtomicFilesInterface.DEFAULT).fare("Pier"));
    }

    /** A known payee whose deposit failed: the paid fare is kept on file so staff can pay it out by hand. */
    @Test void outstandingDepositCanBeReconciled(@TempDir Path folder) throws Exception {
        var fares = Fares.open(folder.resolve("fares.yml"), AtomicFilesInterface.DEFAULT);
        var rider = java.util.UUID.randomUUID();
        var world = java.util.UUID.randomUUID();
        fares.recordPayout(rider, "Treasury", 3.5, "West End", world);
        try (var files = Files.list(folder.resolve("unpaid-fares"))) {
            var entry = YamlConfiguration.loadConfiguration(files.findFirst().orElseThrow().toFile());
            assertEquals(rider.toString(), entry.getString("rider"));
            assertEquals(world.toString(), entry.getString("world"));
            assertEquals("Treasury", entry.getString("payee"));
            assertEquals("West End", entry.getString("station"));
            assertEquals(3.5, entry.getDouble("amount"));
        }
    }

    @Test void lateralShiftRequiresParallelAxis() {
        var north = org.bukkit.block.BlockFace.NORTH;
        assertTrue(CartBlocks.parallel(org.bukkit.block.data.Rail.Shape.ASCENDING_SOUTH, north));
        assertFalse(CartBlocks.parallel(org.bukkit.block.data.Rail.Shape.EAST_WEST, north));
        assertFalse(CartBlocks.parallel(org.bukkit.block.data.Rail.Shape.NORTH_WEST, north));
    }

    @Test void freightContainerCanBeSelectedByFace() {
        var sign = RailSign.parse("[rails]", new String[]{"[rails]", "freight", "load west", "90"});
        assertEquals(org.bukkit.block.BlockFace.WEST, sign.direction());
        assertEquals("load", sign.text());
        assertEquals(60, sign.seconds());
        assertNull(RailSign.parse("[rails]", new String[]{"[rails]", "freight", "load unknown", ""}));
    }

    @Test void typoSuggestionsPreferNearMatches() {
        assertTrue(StationNames.difference("Centarl", "Central") < StationNames.difference("Centarl", "Harbor"));
        assertEquals(0, StationNames.difference("West End", "WEST END"));
    }

    @Test void offlineReturnSavesNamedCartBeforeRemovingEntity(@TempDir Path folder) throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        doReturn(folder.toFile()).when(plugin).getDataFolder();
        Minecart cart = mock(Minecart.class);
        UUID owner = UUID.randomUUID(), id = UUID.randomUUID();
        when(cart.getUniqueId()).thenReturn(id);
        when(cart.getType()).thenReturn(org.bukkit.entity.EntityType.MINECART);
        when(cart.getCustomName()).thenReturn("Morning express");
        Path pending = folder.resolve("returns").resolve(owner.toString()).resolve(id + ".yml");
        doAnswer(invocation -> { assertTrue(Files.isRegularFile(pending)); return null; }).when(cart).remove();
        call(new CartReturns(plugin), "returnCart", new Class<?>[]{Minecart.class, UUID.class, Player.class}, cart, owner, null);
        var record = YamlConfiguration.loadConfiguration(pending.toFile());
        assertEquals("MINECART", record.getString("material"));
        assertEquals("Morning express", record.getString("name"));
        verify(cart).remove();
    }

    @Test void ordinaryWaitRestoresFromCartData() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        Minecart cart = mock(Minecart.class);
        UUID id = UUID.randomUUID();
        when(cart.getUniqueId()).thenReturn(id);
        var data = mock(PersistentDataContainer.class);
        when(cart.getPersistentDataContainer()).thenReturn(data);
        var wait = new NamespacedKey("vystormrails", "station_wait");
        when(data.get(wait, PersistentDataType.STRING)).thenReturn("12345|WEST|0.4|West End");
        var holds = new java.util.HashMap<UUID, Object>();
        field(plugin, "holds", holds);
        call(new StationHolds(plugin), "restoreWait", new Class<?>[]{Minecart.class}, cart);
        assertTrue(holds.get(id).toString().contains("station=West End"));
        holds.clear();
        when(data.get(wait, PersistentDataType.STRING)).thenReturn("12345|WEST|NaN|West End");
        call(new StationHolds(plugin), "restoreWait", new Class<?>[]{Minecart.class}, cart);
        assertTrue(holds.isEmpty());
        verify(data).remove(wait);
    }

    private static PersistentDataContainer data() {
        var values = new java.util.HashMap<NamespacedKey, Object>();
        return mock(PersistentDataContainer.class, call -> switch (call.getMethod().getName()) {
            case "get" -> values.get(call.getArgument(0));
            case "set" -> { values.put(call.getArgument(0), call.getArgument(2)); yield null; }
            case "has" -> values.containsKey(call.getArgument(0));
            case "remove" -> { values.remove(call.getArgument(0)); yield null; }
            default -> RETURNS_DEFAULTS.answer(call);
        });
    }

    private static org.bukkit.World world() {
        var world = mock(org.bukkit.World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        return world;
    }

    @Test void personalDestinationsMigrateOnceAndRemainInTheirWorld() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        when(plugin.owner.namespace()).thenReturn("vystormrails");
        Player player = mock(Player.class);
        PersistentDataContainer playerData = data();
        when(player.getPersistentDataContainer()).thenReturn(playerData);
        var original = world();
        var elsewhere = world();
        when(player.getWorld()).thenReturn(original);
        NamespacedKey legacy = new NamespacedKey("vystormrails", "dest");
        field(plugin, "destKey", legacy);
        playerData.set(legacy, PersistentDataType.STRING, "High Street");
        assertEquals("High Street", plugin.destination(player));
        assertFalse(playerData.has(legacy));
        when(player.getWorld()).thenReturn(elsewhere);
        assertNull(plugin.destination(player));
        when(player.getWorld()).thenReturn(original);
        assertEquals("High Street", plugin.destination(player));
    }

    @Test void savedPersonalChoiceCannotRedirectAnAssignedCart() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        when(plugin.owner.namespace()).thenReturn("vystormrails");
        Player player = mock(Player.class);
        Minecart cart = mock(Minecart.class);
        var cartData = data();
        var playerData = data();
        when(cart.getPersistentDataContainer()).thenReturn(cartData);
        when(player.getPersistentDataContainer()).thenReturn(playerData);
        when(player.getVehicle()).thenReturn(cart);
        var world = world();
        when(player.getWorld()).thenReturn(world);
        var dest = new NamespacedKey("vystormrails", "dest");
        field(plugin, "destKey", dest);
        field(plugin, "lang", mock(Vystorm.vystorm_core.lang.Lang.class));
        doReturn(false).when(plugin).off(player, RailSwitches.DESTINATIONS);
        cartData.set(new NamespacedKey("vystormrails", "line"), PersistentDataType.STRING, "metro");
        cartData.set(dest, PersistentDataType.STRING, "Platform A");
        plugin.setDestination(player, "My stop");
        assertEquals("My stop", plugin.destination(player));
        assertEquals("Platform A", cartData.get(dest, PersistentDataType.STRING));
        plugin.setDestination(player, null);
        assertEquals("Platform A", cartData.get(dest, PersistentDataType.STRING));
    }

    @Test void quietSpeedometerAndParkingAreIndependentRememberedChoices() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        Player player = mock(Player.class);
        var playerData = data();
        when(player.getPersistentDataContainer()).thenReturn(playerData);
        field(plugin, "lang", mock(Vystorm.vystorm_core.lang.Lang.class));
        doReturn(false).when(plugin).off(player, RailSwitches.INFO);
        for (String option : List.of("quiet", "speedometer", "park"))
            call(new RailsCommand(plugin), "preference", new Class<?>[]{Player.class, String.class}, player, option);
        for (String key : List.of("quiet", "hide_speed", "park_on_exit"))
            assertTrue(playerData.has(new NamespacedKey("vystormrails", key), PersistentDataType.BYTE));
        call(new RailsCommand(plugin), "preference", new Class<?>[]{Player.class, String.class}, player, "quiet");
        assertFalse(playerData.has(new NamespacedKey("vystormrails", "quiet"), PersistentDataType.BYTE));
        assertTrue(playerData.has(new NamespacedKey("vystormrails", "hide_speed"), PersistentDataType.BYTE));
    }

    @Test void clearingArrivalKeepsOtherPassengersAndOtherPlatforms() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        when(plugin.owner.namespace()).thenReturn("vystormrails");
        var cart = mock(Minecart.class);
        var cartData = data();
        var dest = new NamespacedKey("vystormrails", "dest");
        field(plugin, "destKey", dest);
        when(cart.getPersistentDataContainer()).thenReturn(cartData);
        var world = world();
        var riders = new java.util.ArrayList<org.bukkit.entity.Entity>();
        for (String name : List.of("Central", "Harbor", "Central")) {
            Player rider = mock(Player.class);
            var riderData = data();
            when(rider.getWorld()).thenReturn(world);
            when(rider.getPersistentDataContainer()).thenReturn(riderData);
            riderData.set(dest, PersistentDataType.STRING, name);
            riders.add(rider);
        }
        riders.getLast().getPersistentDataContainer().set(new NamespacedKey("vystormrails", "platform/" + world.getUID()), PersistentDataType.LONG, 99L);
        when(cart.getPassengers()).thenReturn(riders);
        call(new Destinations(plugin), "clearDestination", new Class<?>[]{Minecart.class, String.class, long.class}, cart, "Central", 17L);
        assertNull(plugin.destination((Player) riders.getFirst()));
        assertEquals("Harbor", plugin.destination((Player) riders.get(1)));
        assertEquals("Central", plugin.destination((Player) riders.getLast()));
    }

    @Test void missingEconomyChangesOnlyTheFareSetupRecommendation() throws Exception {
        Path setup = Path.of("src/main/resources/setup.yml");
        var questions = com.google.gson.JsonParser.parseString(Files.readString(setup)).getAsJsonObject().getAsJsonArray("questions");
        try (var result = RailsBootstrap.setupWithoutEconomy(Files.newInputStream(setup))) {
            var effective = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(result, java.nio.charset.StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonArray("questions");
            assertEquals(questions.size(), effective.size());
            for (int i = 0; i < questions.size(); i++) {
                var original = questions.get(i).getAsJsonObject();
                var actual = effective.get(i).getAsJsonObject();
                if (original.get("id").getAsString().equals("fares")) {
                    assertEquals("on", original.get("recommended").getAsString());
                    assertEquals("off", actual.get("recommended").getAsString());
                    assertEquals(original.get("options"), actual.get("options"));
                    for (String code : original.getAsJsonObject("text").keySet())
                        assertNotEquals(original.getAsJsonObject("text").get(code), actual.getAsJsonObject("text").get(code));
                } else assertEquals(original, actual);
            }
        }
    }

    @Test void failedDepartureCannotChargeRiders() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        Minecart cart = mock(Minecart.class);
        var cartData = data();
        UUID id = UUID.randomUUID();
        when(cart.getUniqueId()).thenReturn(id);
        when(cart.isValid()).thenReturn(true);
        when(cart.getPersistentDataContainer()).thenReturn(cartData);
        var server = mock(org.bukkit.Server.class);
        doReturn(server).when(plugin).getServer();
        when(server.getEntity(id)).thenReturn(cart);
        var lines = mock(TrainLines.class);
        when(lines.depart(cart)).thenReturn(false);
        field(plugin, "lines", lines);
        field(plugin, "holds", new java.util.HashMap<>());
        cartData.set(TrainLines.STATION, PersistentDataType.STRING, "Central");
        plugin.lineHold(cart, 1, org.bukkit.block.BlockFace.WEST, .4);
        call(new StationHolds(plugin), "tickHolds", new Class<?>[0]);
        verify(lines).depart(cart);
        verify(plugin, never()).faresEnabled();
        verify(cart, never()).setVelocity(any());
    }

    @Test void lineOwnerExitingSingleCartDoesNotPickItUp() throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        var player = mock(Player.class);
        var cart = mock(org.bukkit.entity.minecart.RideableMinecart.class);
        var cartData = data();
        var riderData = data();
        var trains = mock(Trains.class);
        field(plugin, "trains", trains);
        field(plugin, "returnOnExit", true);
        var ownerKey = new NamespacedKey("vystormrails", "owner");
        field(plugin, "ownerKey", ownerKey);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.hasPermission("vystormrails.use")).thenReturn(true);
        when(player.getGameMode()).thenReturn(org.bukkit.GameMode.SURVIVAL);
        when(player.getPersistentDataContainer()).thenReturn(riderData);
        when(cart.getPersistentDataContainer()).thenReturn(cartData);
        cartData.set(ownerKey, PersistentDataType.STRING, id.toString());
        cartData.set(new NamespacedKey("vystormrails", "line"), PersistentDataType.STRING, "metro");
        plugin.onExit(new org.bukkit.event.vehicle.VehicleExitEvent(cart, player));
        verify(plugin, never()).getServer();
        verify(cart, never()).remove();
    }

    @Test void protectedCartRequiresBothManagementAndAreaPermission() throws Exception {
        var owner = mock(org.bukkit.plugin.Plugin.class);
        when(owner.namespace()).thenReturn("vystormrails");
        var lang = mock(Vystorm.vystorm_core.lang.Lang.class);
        var flags = mock(RailsFlags.class);
        var trains = new Trains(owner, lang, flags);
        var player = mock(Player.class);
        var cart = mock(Minecart.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(cart.getUniqueId()).thenReturn(UUID.randomUUID());
        var cartData = data();
        when(cart.getPersistentDataContainer()).thenReturn(cartData);
        cartData.set(new NamespacedKey("vystormrails", "owner"), PersistentDataType.STRING, UUID.randomUUID().toString());
        when(flags.allowedOrTell(RailsFlags.Key.TRAINS, player, cart.getLocation())).thenReturn(true);
        assertFalse(trains.maySplit(player, cart));
        when(player.hasPermission("vystormrails.train.manage")).thenReturn(true);
        assertTrue(trains.maySplit(player, cart));
        when(flags.allowedOrTell(RailsFlags.Key.TRAINS, player, cart.getLocation())).thenReturn(false);
        assertFalse(trains.maySplit(player, cart));
    }

    @Test void setupMakesSpeedsAndMobChoicesExplicit() throws Exception {
        var questions = com.google.gson.JsonParser.parseString(Files.readString(Path.of("src/main/resources/setup.yml")))
                .getAsJsonObject().getAsJsonArray("questions");
        var indexed = new java.util.HashMap<String, com.google.gson.JsonObject>();
        questions.forEach(entry -> indexed.put(entry.getAsJsonObject().get("id").getAsString(), entry.getAsJsonObject()));
        assertEquals("off", indexed.get("mob-damage").get("recommended").getAsString());
        assertEquals("off", indexed.get("mob-pickup").get("recommended").getAsString());
        for (var option : indexed.get("speed").getAsJsonArray("options")) {
            var row = option.getAsJsonObject();
            String cap = row.get("id").getAsString().equals("normal") ? "72" : "108";
            for (var label : row.getAsJsonObject("label").entrySet()) {
                assertTrue(label.getValue().getAsString().contains(cap));
                assertTrue(label.getValue().getAsString().contains("29"));
            }
        }
    }

    @Test void keepsHistoricalHeadersAcrossRestart(@TempDir Path folder) throws Exception {
        RailsPlugin plugin = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        doReturn(folder.toFile()).when(plugin).getDataFolder();
        field(plugin, "header", "[metro]");
        call(new RailsConfig(plugin), "loadHeaders", new Class<?>[]{String.class}, "[rails]");
        field(plugin, "header", "[train]");
        call(new RailsConfig(plugin), "loadHeaders", new Class<?>[]{String.class}, "[metro]");
        RailsPlugin restarted = TestCore.attach(mock(RailsPlugin.class, CALLS_REAL_METHODS));
        doReturn(folder.toFile()).when(restarted).getDataFolder();
        field(restarted, "header", "[train]");
        call(new RailsConfig(restarted), "loadHeaders", new Class<?>[]{String.class}, "[rails]");
        java.util.Set<String> accepted = field(restarted, "acceptedHeaders");
        assertTrue(accepted.contains("[METRO]"));
        assertFalse(accepted.contains("[train]"));
    }

    @Test void repairedNetworkRetainsRediscoveredTrack() throws Exception {
        Network restored = new Network(), interim = new Network();
        restored.add(1, 0);
        interim.add(2, 0);
        interim.station(new Network.Station("Market", 2, 64, 0));
        restored.mergeSurvey(interim);
        Network roundTrip = Network.load(restored.save());
        assertEquals(2, roundTrip.size());
        assertEquals("Market", roundTrip.nearest(2, 0).name());
    }

    @Test void freightExchangeLeavesFreshDeliveryAtAnEmptyDepot() {
        var cart = mock(org.bukkit.inventory.Inventory.class);
        var depot = mock(org.bukkit.inventory.Inventory.class);
        var incoming = mock(org.bukkit.inventory.ItemStack.class);
        var offer = mock(org.bukkit.inventory.ItemStack.class);
        var cargoMaterial = mock(org.bukkit.Material.class);
        when(incoming.getType()).thenReturn(cargoMaterial);
        when(incoming.getAmount()).thenReturn(20);
        when(incoming.clone()).thenReturn(offer);
        when(cart.getStorageContents()).thenReturn(new org.bukkit.inventory.ItemStack[]{incoming});
        when(depot.getStorageContents()).thenReturn(new org.bukkit.inventory.ItemStack[]{null},
                new org.bukkit.inventory.ItemStack[]{incoming});
        assertEquals(20, Freight.exchange(cart, depot, 30));
        verify(cart).setItem(0, null);
        verify(cart, never()).addItem(any(org.bukkit.inventory.ItemStack[].class));
        verify(depot).addItem(offer);
    }

    @Test void tutorialRegistrationTracksReloadInBothDirections() throws Exception {
        RailsPlugin plugin = mock(RailsPlugin.class, CALLS_REAL_METHODS);
        var core = mock(Vystorm.vystorm_core.API.class);
        var owner = mock(org.bukkit.plugin.java.JavaPlugin.class);
        var gui = mock(Vystorm.vystorm_core._uiMethods.autoGui.GuiInteface.class);
        var config = new YamlConfiguration();
        field(plugin, "core", core);
        field(plugin, "owner", owner);
        when(core.gui()).thenReturn(gui);
        doReturn(config).when(plugin).getConfig();
        config.set("tutorial.enabled", true);
        call(new RailsConfig(plugin), "updateTutorial", new Class<?>[0]);
        call(new RailsConfig(plugin), "updateTutorial", new Class<?>[0]);
        verify(core).registerTutorial(owner);
        config.set("tutorial.enabled", false);
        call(new RailsConfig(plugin), "updateTutorial", new Class<?>[0]);
        verify(gui).unregisterMenu(owner, "tutorial");
    }

    @Test void ticketPreviewAccountsForExpiryDuringDwell(@TempDir Path folder) throws Exception {
        RailsPlugin plugin = mock(RailsPlugin.class, CALLS_REAL_METHODS);
        Player player = mock(Player.class);
        Minecart cart = mock(Minecart.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        var fares = Fares.open(folder.resolve("fares.yml"), AtomicFilesInterface.DEFAULT);
        fares.set("Pier", 5);
        long now = System.currentTimeMillis();
        long expiry = fares.buy(id, now, 1);
        var core = mock(Vystorm.vystorm_core.API.class);
        var vault = mock(Vystorm.vystorm_core._integrations.vault.VaultInterface.class);
        var flags = mock(RailsFlags.class);
        var lang = mock(Vystorm.vystorm_core.lang.Lang.class);
        when(core.vault()).thenReturn(vault);
        when(vault.isEconomyAvailable()).thenReturn(true);
        when(vault.format(5)).thenReturn("5 coins");
        when(flags.allowed(RailsFlags.Key.FARES, player, null)).thenReturn(true);
        field(plugin, "core", core);
        field(plugin, "fares", fares);
        field(plugin, "flags", flags);
        field(plugin, "lang", lang);
        doReturn(true).when(plugin).faresEnabled();
        doReturn(new YamlConfiguration()).when(plugin).getConfig();   // no fares.payee: fares leave the economy
        var types = new Class<?>[]{Player.class, Minecart.class, String.class, long.class};
        call(new FareDesk(plugin), "previewFare", types, player, cart, "Pier", expiry - 1);
        verify(lang, never()).send(player, "fare-preview", "fare", "5 coins");
        call(new FareDesk(plugin), "previewFare", types, player, cart, "Pier", expiry);
        verify(lang).send(player, "fare-preview", "fare", "5 coins");
        verify(vault, never()).withdraw(any(), anyDouble());
    }

    @Test void surveyAddsOnlyRailsStillPresentInALoadedChunk() throws Exception {
        var plugin = mock(RailsPlugin.class);
        var server = mock(org.bukkit.Server.class);
        var world = world();
        var chunk = mock(org.bukkit.Chunk.class);
        var snapshot = mock(org.bukkit.ChunkSnapshot.class);
        var live = mock(org.bukkit.block.Block.class);
        var removed = mock(org.bukkit.block.Block.class);
        var network = new Network();
        when(plugin.getServer()).thenReturn(server);
        when(plugin.network(world)).thenReturn(network);
        when(chunk.getWorld()).thenReturn(world);
        when(server.getWorld(world.getUID())).thenReturn(world);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(world.getChunkAt(0, 0)).thenReturn(chunk);
        when(chunk.getChunkSnapshot(false, false, false)).thenReturn(snapshot);
        when(world.getMinHeight()).thenReturn(64);
        when(world.getMaxHeight()).thenReturn(65);
        when(snapshot.getBlockType(anyInt(), eq(64), anyInt())).thenReturn(org.bukkit.Material.AIR);
        when(snapshot.getBlockType(0, 64, 0)).thenReturn(org.bukkit.Material.RAIL);
        when(snapshot.getBlockType(1, 64, 0)).thenReturn(org.bukkit.Material.RAIL);
        when(world.getBlockAt(0, 64, 0)).thenReturn(live);
        when(world.getBlockAt(1, 64, 0)).thenReturn(removed);
        when(live.getType()).thenReturn(org.bukkit.Material.RAIL);
        when(removed.getType()).thenReturn(org.bukkit.Material.AIR);
        var survey = new RailSurvey(plugin);
        call(survey, "enqueue", new Class<?>[]{org.bukkit.Chunk.class}, chunk);
        survey.tick();
        assertEquals(1, network.size());
        assertTrue(network.any(0, 0, 1));
        when(world.isChunkLoaded(0, 0)).thenReturn(false);
        survey.tick();
        verify(world, times(1)).getChunkAt(0, 0);
    }

    @Test void longWaitsUseHoursAndMinutesInTheRidersLanguage() throws Exception {
        RailsPlugin plugin = mock(RailsPlugin.class, CALLS_REAL_METHODS);
        var player = mock(Player.class);
        var lang = mock(Vystorm.vystorm_core.lang.Lang.class);
        field(plugin, "lang", lang);
        plugin.waitText(player, 181);
        verify(lang).plain(player, "rail-minutes", "minutes", 4L);
        plugin.waitText(player, 7260);
        verify(lang).plain(player, "rail-hours-minutes", "hours", 2L, "minutes", 1L);
    }

    @Test void signHelpListsAcceptedActionsInEveryLanguage() {
        for (String code : List.of("de","en","fr","es","it","pt_br","ru","zh_cn","nl","pl","id","ja","ko","tr","vi","el")) {
            var lang = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/lang", code + ".yml").toFile());
            for (String action : List.of("station","speed","dest","switch","collect","freight"))
                assertTrue(lang.getString("sign-invalid").contains(action), code + " " + action);
        }
    }
}
