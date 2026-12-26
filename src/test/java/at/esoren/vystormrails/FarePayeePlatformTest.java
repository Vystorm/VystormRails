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
