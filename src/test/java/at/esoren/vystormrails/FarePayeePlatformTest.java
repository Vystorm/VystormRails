package at.esoren.vystormrails;

import at.esoren.vystormrails.fares.Fares;
import at.esoren.vystormrails.network.RailClock;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core._integrations.vault.VaultInterface;
import Vystorm.vystorm_core.compat.CompatInterface;
import Vystorm.vystorm_core.compat.PlatformCompatInterface;
import Vystorm.vystorm_core.lang.Lang;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Spigot has no {@code Bukkit.getOfflinePlayerIfCached} (Paper API). A paid fare with {@code fares.payee} set called it
 * directly, so on Spigot the fare was taken from the rider, the payee got nothing and the cart was not sent off
 * (NoSuchMethodError in the station task). The payee lookup goes through Core's platform part, which has a Spigot
 * fallback. Without a server a direct Bukkit call fails here too, so this test also shows the old path.
 */
class FarePayeePlatformTest {
    @Test
    void givenAPayee_whenARiderPaysAFare_thenThePayeeIsLookedUpThroughCoreAndPaid(@TempDir Path dir) throws Exception {
        RailsPlugin plugin = mock(RailsPlugin.class, CALLS_REAL_METHODS);
        Fares fares = new Fares(dir.resolve("fares.yml"), Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        fares.set("Central", 3);
        YamlConfiguration config = new YamlConfiguration();
        config.set("fares.payee", "Owner");
        doReturn(config).when(plugin).getConfig();

        OfflinePlayer owner = mock(OfflinePlayer.class);
        PlatformCompatInterface platform = mock(PlatformCompatInterface.class);
        when(platform.getOfflinePlayerIfCached("Owner")).thenReturn(owner);
        CompatInterface compat = mock(CompatInterface.class);
        when(compat.platform()).thenReturn(platform);
        VaultInterface economy = mock(VaultInterface.class);
        when(economy.isEconomyAvailable()).thenReturn(true);
        when(economy.has(any(), anyDouble())).thenReturn(true);
        when(economy.withdraw(any(), anyDouble())).thenReturn(new VaultInterface.Transaction(true, 3, 0, null));
        when(economy.format(anyDouble())).thenReturn("3");
        API core = mock(API.class);
        when(core.compat()).thenReturn(compat);
        when(core.vault()).thenReturn(economy);
        RailsFlags flags = mock(RailsFlags.class);
        set(plugin, "flags", flags);
        set(plugin, "fares", fares);
        set(plugin, "core", core);
        set(plugin, "lang", mock(Lang.class));

        Player rider = mock(Player.class);
        when(rider.getUniqueId()).thenReturn(UUID.randomUUID());
        Minecart cart = mock(Minecart.class);
        Player exempt = mock(Player.class);
        var station = new org.bukkit.Location(null, 1, 65, 2);
        when(cart.getLocation()).thenReturn(station);
        when(flags.allowed(RailsFlags.Key.FARES, rider, station)).thenReturn(true);
        when(cart.getPassengers()).thenReturn(List.of(rider, exempt));

        var charge = FareDesk.class.getDeclaredMethod("chargeFares", Minecart.class, String.class);
        charge.setAccessible(true);
        assertDoesNotThrow(() -> charge.invoke(new FareDesk(plugin), cart, "Central"));
        verify(flags).allowed(RailsFlags.Key.FARES, exempt, station);
        verify(economy, never()).has(eq(exempt), anyDouble());
        verify(cart, never()).removePassenger(exempt);
        verify(economy).withdraw(rider, 3.0);
        verify(platform).getOfflinePlayerIfCached("Owner");
        verify(economy).deposit(owner, 3.0);
    }

    /** What one charge needs: a rider in a cart at station "Central" with fare 3 and a payee name in the config. */
    private record Desk(RailsPlugin plugin, PlatformCompatInterface platform, VaultInterface economy, Player rider, Minecart cart) {
        void charge() throws Exception {
            var charge = FareDesk.class.getDeclaredMethod("chargeFares", Minecart.class, String.class);
            charge.setAccessible(true);
            charge.invoke(new FareDesk(plugin), cart, "Central");
        }
    }

    private static Desk desk(Path dir, String payee) throws Exception {
        RailsPlugin plugin = mock(RailsPlugin.class, CALLS_REAL_METHODS);
        Fares fares = new Fares(dir.resolve("fares.yml"), Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        fares.set("Central", 3);
        YamlConfiguration config = new YamlConfiguration();
        config.set("fares.payee", payee);
        doReturn(config).when(plugin).getConfig();
        PlatformCompatInterface platform = mock(PlatformCompatInterface.class);
        CompatInterface compat = mock(CompatInterface.class);
        when(compat.platform()).thenReturn(platform);
        VaultInterface economy = mock(VaultInterface.class);
        when(economy.isEconomyAvailable()).thenReturn(true);
        when(economy.has(any(), anyDouble())).thenReturn(true);
        when(economy.withdraw(any(), anyDouble())).thenReturn(new VaultInterface.Transaction(true, 3, 0, null));
        when(economy.format(anyDouble())).thenReturn("3");
        API core = mock(API.class);
        when(core.compat()).thenReturn(compat);
        when(core.vault()).thenReturn(economy);
        RailsFlags flags = mock(RailsFlags.class);
        set(plugin, "flags", flags);
        set(plugin, "fares", fares);
        set(plugin, "core", core);
        set(plugin, "lang", mock(Lang.class));
        Player rider = mock(Player.class);
        when(rider.getUniqueId()).thenReturn(UUID.randomUUID());
        Minecart cart = mock(Minecart.class);
        var station = new org.bukkit.Location(null, 1, 65, 2);
        when(cart.getLocation()).thenReturn(station);
        when(flags.allowed(RailsFlags.Key.FARES, rider, station)).thenReturn(true);
        when(cart.getPassengers()).thenReturn(List.of(rider));
        return new Desk(plugin, platform, economy, rider, cart);
    }

    @Test void givenAnUnknownPayee_whenARiderLeavesAStation_thenTheRiderKeepsTheMoneyAndTheConsoleIsWarnedOnce(@TempDir Path dir) throws Exception {
        Desk desk = desk(dir, "Ghost");
        when(desk.platform().getOfflinePlayerIfCached("Ghost")).thenReturn(null);
        List<String> warnings = new java.util.ArrayList<>();
        var log = java.util.logging.Logger.getLogger("VystormRails");
        var handler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord record) {
                if (record.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue()) warnings.add(record.getMessage());
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        log.addHandler(handler);
        try {
            desk.charge();
            desk.charge();
        } finally { log.removeHandler(handler); }
        verify(desk.economy(), never()).withdraw(any(), anyDouble());
        verify(desk.economy(), never()).deposit(any(), anyDouble());
        verify(desk.cart(), never()).removePassenger(desk.rider());
        assertFalse(java.nio.file.Files.exists(dir.resolve("unpaid-fares")), "no payout record nobody pays out");
        assertEquals(1, warnings.stream().filter(line -> line.contains("Ghost")).count(), "one console warning, not one per ride: " + warnings);
    }

    @Test void givenAnUnknownPayee_whenARiderWaitsAtAStation_thenNoFareIsAnnounced(@TempDir Path dir) throws Exception {
        for (boolean known : new boolean[] {true, false}) {
            Desk desk = desk(dir.resolve(known ? "known" : "unknown"), "Owner");
            when(desk.platform().getOfflinePlayerIfCached("Owner")).thenReturn(known ? mock(OfflinePlayer.class) : null);
            Lang lang = mock(Lang.class);
            set(desk.plugin(), "lang", lang);
            new FareDesk(desk.plugin()).previewFare(desk.rider(), desk.cart(), "Central", 0);
            verify(lang, times(known ? 1 : 0)).send(eq(desk.rider()), eq("fare-preview"), any(), any());
        }
    }

    @Test void givenAKnownPayeeWhoseDepositFails_whenARiderPays_thenTheFareIsRecordedForPayout(@TempDir Path dir) throws Exception {
        Desk desk = desk(dir, "Owner");
        OfflinePlayer owner = mock(OfflinePlayer.class);
        when(desk.platform().getOfflinePlayerIfCached("Owner")).thenReturn(owner);
        when(desk.economy().deposit(owner, 3.0)).thenReturn(new VaultInterface.Transaction(false, 0, 0, "bank closed"));
        desk.charge();
        verify(desk.economy()).withdraw(desk.rider(), 3.0);
        try (var records = java.nio.file.Files.list(dir.resolve("unpaid-fares"))) {
            assertEquals(1, records.count());
        }
    }

    @Test void ticketExtensionQuotesExpiryAndChargesOnlyOnConfirmation(@TempDir Path dir) throws Exception {
        RailsPlugin plugin = mock(RailsPlugin.class, CALLS_REAL_METHODS);
        Fares fares = new Fares(dir.resolve("fares.yml"), Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        Player rider = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(rider.getUniqueId()).thenReturn(id);
        when(rider.hasPermission(anyString())).thenReturn(true);
        long now = System.currentTimeMillis();
        long prior = fares.buy(id, now, 24);
        var config = new YamlConfiguration();
        doReturn(config).when(plugin).getConfig();
        API core = mock(API.class);
        var dialogs = mock(Vystorm.vystorm_core._uiMethods.dialog.DialogInterface.class);
        when(core.dialogs()).thenReturn(dialogs);
        var vault = mock(VaultInterface.class);
        when(core.vault()).thenReturn(vault);
        when(vault.isEconomyAvailable()).thenReturn(true);
        when(vault.has(rider, 50)).thenReturn(true);
        when(vault.format(50)).thenReturn("50 coins");
        when(vault.withdraw(rider, 50)).thenReturn(new VaultInterface.Transaction(true, 50, 0, null));
        set(plugin, "core", core);
        set(plugin, "fares", fares);
        var lang = mock(Lang.class);
        set(plugin, "lang", lang);
        plugin.confirmTicket(rider, () -> {});
        verify(lang).plain(rider, "rails-ticket-quote", "price", "50 coins", "expiry",
                RailClock.ticketQuoteTime(prior + 86_400_000L));
        var confirm = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(dialogs).confirm(any(), eq(rider), any(), any(), confirm.capture(), any(), any());
        verify(vault, never()).withdraw(any(), anyDouble());
        assertEquals(prior, fares.ticket(id, now));
        confirm.getValue().run();
        verify(vault).withdraw(rider, 50);
        assertEquals(prior + 86_400_000L, fares.ticket(id, now));
    }

    @Test void ticketQuoteShowsAPlainDateAndTimeInsteadOfATimestamp() {
        long millis = java.time.Instant.parse("2026-12-13T14:05:42.123Z").toEpochMilli();
        assertEquals("2026-12-13 14:05", RailClock.ticketQuoteTime(millis));
    }

    private static void set(Object target, String name, Object value) throws Exception {
        var field = RailsPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
