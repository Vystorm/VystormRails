package at.esoren.vystormrails;

import at.esoren.vystormrails.fares.Fares;
import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.menu.RailsPanel;
import at.esoren.vystormrails.network.RailClock;
import static at.esoren.vystormrails.RailsFlags.Key.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;

/**
 * Fares and day tickets: previews at stations, charging on departure, the ticket dialog and {@code /rails fare}.
 * Split out of {@link RailsPlugin}; the state stays there. Server thread (Folia: the player's or cart's thread) only.
 */
final class FareDesk {
    private final RailsPlugin rails;

    FareDesk(RailsPlugin rails) { this.rails = rails; }

    void previewFare(Player player, Minecart cart, String station, long departure) {
        if (!rails.faresEnabled()) return;
        double price = rails.fares.fare(RailsPlugin.worldId(cart), station);
        var vault = rails.economy();
        if (price <= 0 || vault == null || payeeUnknown()) return;   // no fare is charged without a known payee
        if (player.hasPermission("vystormrails.fare.free") || !rails.flags.allowed(FARES, player, cart.getLocation())) return;
        long now = System.currentTimeMillis(), expiry = rails.fares.ticket(player.getUniqueId(), now);
        if (expiry > now) showExpiry(player, expiry, now);
        if (expiry <= Math.max(now, departure)) rails.lang.send(player, "fare-preview", "fare", vault.format(price));
    }

    private void showExpiry(Player player, long expiry, long now) {
        rails.lang.send(player, "ticket-expiry", "minutes", Math.ceilDiv(expiry - now, 60_000L), "expiry", RailClock.clockTime(expiry));
    }

    void chargeFares(Minecart cart, String station) {
        if (!rails.faresEnabled()) return;
        double fare = rails.fares.fare(RailsPlugin.worldId(cart), station);
        if (fare <= 0) return;
        var economy = rails.economy();
        if (economy == null) return;
        long now = System.currentTimeMillis();
        String payee = payee();
        // Core's platform part: Bukkit.getOfflinePlayerIfCached is Paper API, Spigot has no such method
        org.bukkit.OfflinePlayer to = payee.isEmpty() ? null : rails.core.compat().platform().getOfflinePlayerIfCached(payee);
        for (Entity rider : List.copyOf(cart.getPassengers())) {
            if (!(rider instanceof Player player) || player.hasPermission("vystormrails.fare.free")) continue;
            if (rails.fares.ticket(player.getUniqueId(), now) > 0 || !rails.flags.allowed(FARES, player, cart.getLocation())) continue;
            if (!payee.isEmpty() && to == null) { warnUnknownPayee(payee); continue; }   // nobody could be paid: the ride stays free
            if (!economy.has(player, fare) || !economy.withdraw(player, fare).successful()) {
                cart.removePassenger(player);
                rails.lang.send(player, "fare.unpaid", "station", station, "fare", economy.format(fare), "ticket", economy.format(dayTicketPrice()));
                continue;
            }
            if (to != null) {
                boolean deposited = false;
                try {
                    var result = economy.deposit(to, fare);
                    deposited = result != null && result.successful();
                } catch (RuntimeException failure) {
                    java.util.logging.Logger.getLogger("VystormRails").warning("Fare deposit failed: " + failure);
                }
                if (!deposited) {
                    try { rails.fares.recordPayout(player.getUniqueId(), payee, fare, station, RailsPlugin.worldId(cart)); }
                    catch (IOException failure) { java.util.logging.Logger.getLogger("VystormRails").severe("Cannot write payout record: " + failure); }
                    java.util.logging.Logger.getLogger("VystormRails").severe("Outstanding fare payout: rider=" + player.getUniqueId()
                            + " amount=" + fare + " station=" + station + " payee=" + payee);
                }
            }
            new Speedometer(rails).pauseSpeedometer(player);
            rails.core.compat().platform().sendActionBar(player, rails.lang.component(player, "fare.paid", "fare", economy.format(fare), "station", station));
        }
    }

    /** fares.payee without surrounding spaces; empty when fares go to nobody. */
    private String payee() {
        String payee = rails.getConfig().getString("fares.payee", "");
        return payee == null ? "" : payee.strip();
    }

    /** Whether fares.payee names somebody this server does not know: then no fare is charged. */
    private boolean payeeUnknown() {
        String payee = payee();
        return !payee.isEmpty() && rails.core.compat().platform().getOfflinePlayerIfCached(payee) == null;
    }

    /** At most one console line per hour, not one per ride. */
    private void warnUnknownPayee(String payee) {
        long now = System.currentTimeMillis();
        if (rails.unknownPayeeWarned != 0 && now - rails.unknownPayeeWarned < 3_600_000L) return;
        rails.unknownPayeeWarned = now;
        java.util.logging.Logger.getLogger("VystormRails").warning("Fare payee is unknown: " + payee
                + ". Riders are not charged until this player has joined the server once, or fares.payee is changed.");
    }

    private double dayTicketPrice() { double p = rails.getConfig().getDouble("fares.day-ticket", 50); return Double.isFinite(p) ? Math.max(0, p) : 50; }

    /**
     * What the station view of the panel and the station chest show (1.23.0): the departures when scheduled lines are
     * on, the fare and the day ticket when fares are on and the player may buy tickets. Null when there is nothing.
     */
    RailsPanel.Board board(Player player, String station) {
        List<TrainLines.Departure> departures = rails.lines != null && RailSwitches.on(rails.getConfig(), RailSwitches.LINES)
                ? rails.lines.board(player.getWorld().getUID(), station, System.currentTimeMillis()) : null;
        boolean tickets = rails.faresEnabled() && (rails.economy() != null || dayTicketPrice() == 0) && player.hasPermission("vystormrails.ticket");
        if (departures == null && !tickets) return null;
        var economy = rails.economy();
        double fare = tickets ? rails.fares.fare(RailsPlugin.worldId(player), station) : 0;
        long now = System.currentTimeMillis(), until = tickets ? rails.fares.ticket(player.getUniqueId(), now) : 0;
        return new RailsPanel.Board(departures, tickets,
                fare <= 0 ? null : economy == null ? String.valueOf(fare) : economy.format(fare),
                economy == null ? "0" : economy.format(dayTicketPrice()),
                until > 0 ? Math.max(1, (until - now + 3_599_999) / 3_600_000) : 0, until, until > 0 || !player.hasPermission("vystormrails.fare.free"));
    }

    /** {@code /rails ticket [buy]}: shows the day ticket or buys one. */
    void confirmTicket(Player player, Runnable back) {
        if (!rails.faresEnabled()) { rails.lang.send(player, RailSwitches.OFF); return; }
        if (!player.hasPermission("vystormrails.ticket")) return;
        long now = System.currentTimeMillis();
        long prior = rails.fares.ticket(player.getUniqueId(), now);
        if (prior == 0 && player.hasPermission("vystormrails.fare.free")) { rails.lang.send(player, "rail-free-rider"); return; }
        double price = dayTicketPrice();
        var economy = rails.economy();
        if (economy == null && price > 0) { rails.lang.send(player, "fare.no-economy"); return; }
        if (rails.fares.all(RailsPlugin.worldId(player)).values().stream().noneMatch(amount -> amount > 0)) rails.lang.send(player, "fare.list-none");
        String formatted = economy == null ? "0" : economy.format(price);
        String expiry = RailClock.ticketQuoteTime(Math.max(now, prior) + 86_400_000L);
        rails.core.dialogs().confirm(rails.owner, player, rails.lang.plain(player, "panel-buy-ticket"),
                rails.lang.plain(player, "rails-ticket-quote", "price", formatted, "expiry", expiry), () -> {
                    if (!player.hasPermission("vystormrails.use") || !player.hasPermission("vystormrails.ticket") || !rails.faresEnabled()) return;
                    if (price != dayTicketPrice() || prior != rails.fares.ticket(player.getUniqueId(), System.currentTimeMillis())) {
                        rails.confirmTicket(player, back);
                        return;
                    }
                    rails.ticket(player, true);
                    back.run();
                }, back, p -> p.isOnline() && p.hasPermission("vystormrails.use") && p.hasPermission("vystormrails.ticket") && rails.faresEnabled());
    }

    void ticket(Player player, boolean buy) {
        if (!rails.faresEnabled()) { rails.lang.send(player, RailSwitches.OFF); return; }
        var economy = rails.economy();
        long now = System.currentTimeMillis();
        long until = rails.fares.ticket(player.getUniqueId(), now);
        if (!buy) {
            if (until == 0 && economy == null && dayTicketPrice() > 0) { rails.lang.send(player, "fare.no-economy"); return; }
            if (until > now && until-now < 3_600_000L) showExpiry(player, until, now);
            else if (until > 0) rails.lang.send(player, "fare.ticket-valid", "hours", Math.max(1, (until - now + 3_599_999) / 3_600_000));
            else rails.lang.send(player, "fare.ticket-none", "price", economy == null ? "0" : economy.format(dayTicketPrice()));
            return;
        }
        if (until == 0 && player.hasPermission("vystormrails.fare.free")) { rails.lang.send(player, "rail-free-rider"); return; }
        double price = dayTicketPrice();
        if (price > 0 && economy == null) { rails.lang.send(player, "fare.no-economy"); return; }
        if (price > 0 && (!economy.has(player, price) || !economy.withdraw(player, price).successful())) { rails.lang.send(player, "fare.too-poor", "price", economy.format(price)); return; }
        try { until = rails.fares.buy(player.getUniqueId(), now, 24); }
        catch (java.io.IOException failure) {
            if (price > 0) economy.deposit(player, price);
            rails.getLogger().warning("fares.yml not saved: " + failure.getMessage()); rails.lang.send(player, "fare.storage"); return;
        }
        rails.lang.send(player, "fare.ticket-bought", "price", price > 0 ? economy.format(price) : "0", "hours", Math.max(1, (until - now + 3_599_999) / 3_600_000));
    }

    void editFare(Player player, String station, Runnable back) {
        UUID world = player.getWorld().getUID();
        if (rails.fares == null || !player.hasPermission("vystormrails.fare")) return;
        rails.core.dialogs().prompt(rails.owner, player, rails.lang.plain(player, "rails-edit-fare"), station,
                String.valueOf(rails.fares.fare(world, station)), amount -> {
                    if (world.equals(player.getWorld().getUID()) && player.hasPermission("vystormrails.fare")
                            && rails.favoriteStation(player, station) != null) rails.fare(player, station, amount.strip());
                    back.run();
                }, back, p -> p.isOnline() && world.equals(p.getWorld().getUID()) && p.hasPermission("vystormrails.use") && p.hasPermission("vystormrails.fare"));
    }

    List<String> fareStations(CommandSender sender) {
        List<String> names = new ArrayList<>();
        if (sender instanceof Player p) names.addAll(rails.stationNames(p));
        if (rails.fares != null) names.addAll(rails.fares.all(sender instanceof Player player ? RailsPlugin.worldId(player) : null).keySet());
        return names.stream().distinct().toList();
    }

    void fareCommand(CommandSender sender, String input) {
        String station = input == null ? null : input.strip(), amount = null;
        List<String> names = station == null ? List.of() : rails.fareStations(sender);
        if (station != null && names.stream().noneMatch(station::equalsIgnoreCase)) {
            int split = station.lastIndexOf(' ');
            if (split > 0) {
                String tail = station.substring(split + 1);
                if (tail.equalsIgnoreCase("off") || tail.matches("[-+0-9.,].*")
                        || names.stream().anyMatch(station.substring(0, split)::equalsIgnoreCase)) {
                    amount = tail;
                    station = station.substring(0, split).strip();
                }
            }
        }
        rails.fare(sender, station, amount);
    }

    void fare(org.bukkit.command.CommandSender sender, String station, String amountText) {
        if (rails.fares == null) { rails.lang.send(sender, "fare.storage"); return; }
        UUID world = sender instanceof Player player ? RailsPlugin.worldId(player) : null;
        var economy = rails.economy();
        if (station == null) {
            if (rails.fares.all(world).isEmpty()) { rails.lang.send(sender, "fare.list-none"); return; }
            rails.fares.all(world).forEach((name, amount) -> rails.lang.send(sender, "fare.row", "station", name, "fare", economy == null ? String.valueOf(amount) : economy.format(amount)));
            return;
        }
        if (amountText == null) { rails.lang.send(sender, "fare.row", "station", station, "fare", economy == null ? String.valueOf(rails.fares.fare(world, station)) : economy.format(rails.fares.fare(world, station))); return; }
        double amount;
        if (amountText.equalsIgnoreCase("off") || amountText.equals("0")) amount = 0;
        else try { amount = Double.parseDouble(amountText.replace(',', '.')); } catch (NumberFormatException bad) { rails.lang.send(sender, "fare.usage"); return; }
        if (!Double.isFinite(amount) || amount < 0 || amount > 1_000_000) { rails.lang.send(sender, "fare.usage"); return; }
        try { rails.fares.set(world, station, amount); }
        catch (java.io.IOException failure) { rails.lang.send(sender, "fare.storage"); return; }
        rails.lang.send(sender, amount > 0 ? "fare.set" : "fare.cleared", "station", station, "fare", economy == null ? String.valueOf(amount) : economy.format(amount));
    }
}
