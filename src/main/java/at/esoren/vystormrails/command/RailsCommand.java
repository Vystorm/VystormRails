package at.esoren.vystormrails.command;

import at.esoren.vystormrails.CartReturns;
import at.esoren.vystormrails.RailSwitches;
import at.esoren.vystormrails.RailsPlugin;
import at.esoren.vystormrails.blocks.CartBlockConfig;
import at.esoren.vystormrails.lines.LineEditor;
import at.esoren.vystormrails.lines.TrainLines;
import at.esoren.vystormrails.network.Favorites;
import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.network.StationNames;
import at.esoren.vystormrails.track.Track;
import Vystorm.vystorm_core.commands.Arg;
import Vystorm.vystorm_core.commands.CommandSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/**
 * {@code /rails} as a Vystorm Core command tree and the subcommands that only answer the sender. Split out of
 * {@link RailsPlugin}. Server thread (Folia: the sender's thread) only.
 * Internal, not API.
 */
public final class RailsCommand {
    private final RailsPlugin rails;

    /** Internal, not API. */
    public RailsCommand(RailsPlugin rails) { this.rails = rails; }

    void preference(Player player, String option) {
        if (option == null) { info(player); return; }
        if (rails.off(player, RailSwitches.INFO)) return;
        if ("claim".equalsIgnoreCase(option)) { new CartReturns(rails).claim(player); return; }
        NamespacedKey key;
        if ("quiet".equalsIgnoreCase(option)) key = RailsPlugin.QUIET;
        else if ("speedometer".equalsIgnoreCase(option)) key = RailsPlugin.HIDE_SPEED;
        else if ("park".equalsIgnoreCase(option)) key = RailsPlugin.PARK;
        else { rails.lang.send(player, "rail-options"); return; }
        var data = player.getPersistentDataContainer();
        boolean active = !data.has(key, PersistentDataType.BYTE);
        if (active) data.set(key, PersistentDataType.BYTE, (byte) 1); else data.remove(key);
        boolean enabled = key.equals(RailsPlugin.HIDE_SPEED) ? !active : active;
        rails.lang.send(player, "rail-option", "option", option, "state", enabled ? "✓" : "✗");
    }

    // ---- command --------------------------------------------------------------------------------------------------

    /**
     * {@code /rails} as a Vystorm Core command tree: names, aliases, usage and help come from {@code commands.rails.*}
     * in the language files (e.g. {@code /schienen ziel}, {@code /铁轨 目的地}); English always works.
     */
    /**
     * Lists a subcommand in tab completion and help only while its switch is on (1.21.0). Core asks at every
     * completion and reads the current config, so a change applies at once; the command still answers the off
     * message. Without a plugin (tests) the node is unchanged.
     */
    private static CommandSpec.Builder hide(RailsPlugin p, CommandSpec.Builder sub, String key) {
        return p == null ? sub : sub.visibleWhen(() -> RailSwitches.on(p.getConfig(), key));
    }

    /** The switches that decide what {@code /rails} lists in tab completion and help. */
    static final List<String> LISTED = List.of(RailSwitches.DESTINATIONS, RailSwitches.MAP, RailSwitches.LINES,
            RailSwitches.STATIONS, RailSwitches.FAVORITES, "fares.enabled", RailSwitches.INFO, "trains.enabled");

    /** Internal, not API. */
    public static List<Boolean> listing(org.bukkit.configuration.ConfigurationSection config) {
        return LISTED.stream().map(key -> RailSwitches.on(config, key)).toList();
    }

    /** After a reload: sends players their command list again when a listed switch changed (Core 0.65.0). Internal, not API. */
    public void refreshIfChanged(List<Boolean> before) {
        if (rails.core != null && !before.equals(listing(rails.getConfig()))) rails.core.command().refresh();
    }

    /** Internal, not API. */
    public static CommandSpec commandSpec(RailsPlugin p) {
        return CommandSpec.command("rails")
                .permission("vystormrails.use")
                .aliases("vrails", "cart")
                .executes(ctx -> { if (ctx.sender() instanceof Player player) p.openNetwork(player); else p.lang.send(ctx.sender(), "console-help"); })
                .sub("dest", s -> hide(p, s, RailSwitches.DESTINATIONS).aliases("destination").playerOnly()
                        .arg(Arg.greedy("name").optional().suggests((ctx, prefix) -> {
                            List<String> options = new ArrayList<>(List.of(ctx.valueName("clear")));
                            for (Network.Station station : p.network(ctx.player().getWorld()).stations())
                                if (!station.name().isBlank() && !options.contains(station.name())) options.add(station.name());
                            return options;
                        }))
                        .executes(ctx -> new RailsCommand(p).destination(ctx.player(), ctx.get("name"), ctx.keyword(ctx.get("name"), "clear") != null)))
                .sub("map", s -> hide(p, s, RailSwitches.MAP).playerOnly().executes(ctx -> p.openNetwork(ctx.player())))
                .sub("line", s -> hide(p, s, RailSwitches.LINES).playerOnly().arg(Arg.greedy("action").optional().suggests((ctx, prefix) -> {
                    String[] raw = ctx.rawArgs();
                    if (raw.length >= 3 && raw[1].equalsIgnoreCase("create")) return LineEditor.suggest(raw, p.stationNames(ctx.player()));
                    return TrainLines.suggest(raw.length - 2, raw.length > 2 ? raw[1] : null, p.lines == null ? List.of() : p.lines.lineIds(ctx.player().getWorld()));
                })).executes(ctx -> {
                    if (p.off(ctx.player(), RailSwitches.LINES)) return;
                    if (p.lines == null) ctx.reply("line-save-failed"); else p.lines.command(ctx.player(), ctx.get("action"));
                }))
                .sub("departures", s -> hide(p, s, RailSwitches.LINES).playerOnly().arg(Arg.greedy("station").optional().suggests((ctx, prefix) ->
                        p.network(ctx.player().getWorld()).stations().stream().map(Network.Station::name)
                                .filter(name -> !name.isBlank()).distinct().toList())).executes(ctx -> {
                    if (p.off(ctx.player(), RailSwitches.LINES)) return;
                    if (p.lines == null) ctx.reply("line-save-failed"); else p.lines.departures(ctx.player(), ctx.get("station"));
                }))
                .sub("stations", s -> hide(p, s, RailSwitches.STATIONS).playerOnly().arg(Arg.greedy("search").optional().suggests((ctx, prefix) -> p.stationNames(ctx.player())))
                        .executes(ctx -> p.stations(ctx.player(), ctx.get("search"))))
                .sub("favorite", s -> hide(p, s, RailSwitches.FAVORITES).playerOnly().arg(Arg.greedy("name").suggests((ctx, prefix) ->
                        p.network(ctx.player().getWorld()).stations().stream().map(Network.Station::name)
                                .filter(name -> !name.isBlank()).distinct().toList()))
                        .executes(ctx -> p.favorite(ctx.player(), ctx.get("name"))))
                .sub("favorites", s -> hide(p, s, RailSwitches.FAVORITES).playerOnly().executes(ctx -> p.openFavorites(ctx.player())))
                .sub("ticket", s -> hide(p, s, "fares.enabled").permission("vystormrails.ticket").playerOnly().executes(ctx -> p.ticket(ctx.player(), false))
                        .sub("buy", b -> b.executes(ctx -> p.confirmTicket(ctx.player(), () -> {}))))
                .sub("fare", s -> s.permission("vystormrails.fare").arg(Arg.greedy("station").optional().suggests((ctx, prefix) ->
                                StationNames.fareSuggestions(p.fareStations(ctx.sender()), ctx.rawArgs())))
                        .executes(ctx -> p.fareCommand(ctx.sender(), ctx.get("station"))))
                .sub("info", s -> hide(p, s, RailSwitches.INFO).playerOnly()
                        .arg(Arg.greedy("option").optional().suggests((ctx, prefix) -> List.of("quiet", "speedometer", "park", "claim")))
                        .executes(ctx -> new RailsCommand(p).preference(ctx.player(), ctx.get("option"))))
                .sub("blocks", s -> hide(p, s, RailSwitches.INFO).executes(ctx -> new RailsCommand(p).blocks(ctx.sender())))
                .sub("uncouple", s -> hide(p, s, "trains.enabled").permission("vystormrails.train").playerOnly().executes(ctx -> {
                    if (p.off(ctx.player(), "trains.enabled")) return;
                    Minecart cart = p.cartOf(ctx.player());
                    if (cart == null) throw ctx.fail("no-cart");
                    if (!p.trains.maySplit(ctx.player(), cart)) return;
                    ctx.reply(p.trains.uncouple(cart) ? "train-uncoupled" : "train-not-coupled");
                }))
                .sub("reload", s -> s.permission("vystormrails.admin").executes(ctx -> {
                    String problem = p.load();
                    if (problem != null) ctx.reply("config-error", "problem", problem);
                    else ctx.reply("reloaded", "blocks", Integer.toString(p.blockSpeeds.size()));
                }))
                .build();
    }

    /** Internal, not API. */
    public Network.Station favoriteStation(Player player, String name) {
        Network network = rails.network(player.getWorld());
        Location at = player.getLocation();
        for (Network.Station station : network.search(name, at.getBlockX(), at.getBlockZ())) {
            if (!station.name().equalsIgnoreCase(name.strip())) continue;
            if (rails.stationStillThere(player.getWorld(), station) && network.stations().contains(station)) return station;
        }
        return null;
    }

    /** Internal, not API. */
    public void favorite(Player player, String name) {
        if (rails.off(player, RailSwitches.FAVORITES)) return;
        Network.Station station = rails.favoriteStation(player, name);
        if (station == null) { rails.lang.send(player, "favorites-missing"); return; }
        UUID world = player.getWorld().getUID();
        List<String> names = Favorites.read(player, world);
        Favorites.Result result = Favorites.add(names, station.name(), rails.favoritesLimit);
        if (result == Favorites.Result.ADDED) Favorites.save(player, world, names);
        rails.lang.send(player, switch (result) {
            case ADDED -> "favorites-added";
            case EXISTS -> "favorites-exists";
            case FULL -> "favorites-full";
        }, "station", station.name(), "limit", Integer.toString(rails.favoritesLimit));
    }

    /** Internal, not API. */
    public void stations(Player player, String query) {
        if (rails.off(player, RailSwitches.STATIONS)) return;
        Location location = player.getLocation();
        List<Network.Station> found = rails.network(player.getWorld()).search(query, location.getBlockX(), location.getBlockZ());
        if (found.isEmpty()) { rails.lang.send(player, "stations-empty"); return; }
        rails.lang.send(player, "stations-header", "shown", Integer.toString(Math.min(10, found.size())), "total", Integer.toString(found.size()));
        for (Network.Station station : found.subList(0, Math.min(10, found.size())))
            rails.lang.send(player, "stations-entry", "station", station.name(),
                    "distance", Integer.toString(Network.distance(station, location.getBlockX(), location.getBlockZ())),
                    "x", Integer.toString(station.x()), "y", Integer.toString(station.y()), "z", Integer.toString(station.z()));
        rails.lang.send(player, "stations-hint");
    }

    private void destination(Player player, String input, boolean clear) {
        if (rails.off(player, RailSwitches.DESTINATIONS)) return;
        if (input == null) {
            String dest = rails.destination(player);
            rails.lang.send(player, dest == null ? "dest-none" : "dest-show", "dest", dest == null ? "" : dest);
            return;
        }
        if (clear || input.strip().equals("-")) { rails.setDestination(player, null); return; }
        String dest = input.strip();
        List<String> names = rails.stationNames(player);
        if (dest.startsWith("=") && dest.length() > 1) { rails.setDestination(player, dest.substring(1).strip()); return; }
        if (names.isEmpty() || names.stream().anyMatch(dest::equalsIgnoreCase)) { rails.setDestination(player, dest); return; }
        List<String> similar = names.stream().filter(name -> StationNames.difference(name, dest) <= Math.max(2, Math.min(4, dest.length() / 4)))
                .sorted(java.util.Comparator.comparingInt(name -> StationNames.difference(name, dest))).limit(3).toList();
        if (similar.isEmpty() || rails.signCache.values().stream().flatMap(Optional::stream)
                .anyMatch(sign -> sign.routes().containsKey(dest.toLowerCase(Locale.ROOT)))) {
            rails.lang.send(player, "rail-custom-label");
            rails.setDestination(player, dest);
        } else rails.lang.send(player, "rail-custom-choice", "dest", dest, "stations", String.join(", ", similar));
    }

    /** Internal, not API. */
    public Minecart cartOf(Player player) {
        return player.getVehicle() instanceof Minecart riding ? riding
                : rails.core.compat().gameplay().getTargetEntity(player, 6) instanceof Minecart looked ? looked : null;
    }

    private void info(Player player) {
        if (rails.off(player, RailSwitches.INFO)) return;
        Minecart cart = rails.cartOf(player);
        if (cart == null) { rails.lang.send(player, "no-cart"); return; }
        String owner = cart.getPersistentDataContainer().get(rails.ownerKey, PersistentDataType.STRING);
        String ownerName = "-";
        try { if (owner != null) ownerName = Optional.ofNullable(rails.getServer().getOfflinePlayer(UUID.fromString(owner)).getName()).orElse("?"); } catch (IllegalArgumentException ignored) { }
        Double own = cart.getPersistentDataContainer().get(rails.speedKey, PersistentDataType.DOUBLE);
        rails.lang.send(player, "info", "kmh", Integer.toString(Track.kmh(cart.getVelocity().length())), "max", Integer.toString(Track.kmh(cart.getMaxSpeed())),
                "speed", own == null ? "-" : Track.kmh(own) + " km/h", "dest", Optional.ofNullable(rails.destination(cart)).orElse("-"), "owner", ownerName);
        if (rails.trains.coupled(cart.getUniqueId())) rails.lang.send(player, "info-train", "cars", Integer.toString(rails.trains.length(cart.getUniqueId())));
    }

    private void sendBlocks(CommandSender sender, String key, List<Material> materials, String speed) {
        var platform = rails.core.compat().platform();
        Component names = Component.join(net.kyori.adventure.text.JoinConfiguration.separator(Component.text(", ")),
                materials.stream().map(m -> Component.translatable(platform.translationKey(m))).toList());
        Component text = rails.lang.component(sender, key, "block", "{material}", "kmh", speed)
                .replaceText(builder -> builder.matchLiteral("{material}").replacement(names));
        platform.sendMessage(sender, text);
    }

    void blocks(CommandSender sender) {
        if (rails.off(sender, RailSwitches.INFO)) return;
        rails.lang.send(sender, "blocks-header");
        var speeds = rails.getConfig().getConfigurationSection("speed.blocks");
        if (speeds != null && (!(sender instanceof Player) || RailSwitches.on(rails.getConfig(), RailSwitches.SPEED_BLOCKS)))
            for (String key : speeds.getKeys(false)) {
                double speed = speeds.getDouble(key);
                if (!Double.isFinite(speed) || speed <= 0) continue;
                speed = Math.min(speed, rails.cap);
                if (sender instanceof Player) {
                    String normalized = key.toUpperCase(Locale.ROOT);
                    List<Material> materials = rails.blockSpeeds.keySet().stream().filter(m -> normalized.startsWith("*")
                            ? m.name().endsWith(normalized.substring(1)) : m.name().equals(normalized)).sorted().toList();
                    if (!materials.isEmpty()) sendBlocks(sender, "blocks-speed", materials, Integer.toString(Track.kmh(speed)));
                } else rails.lang.send(sender, "blocks-speed", "block", CartBlockConfig.name(key), "kmh", Integer.toString(Track.kmh(speed)));
            }
        for (String[] line : rails.cartBlocks.describe()) {
            String key = line[0];
            if (sender instanceof Player) {
                if (key.equals("blocks-slide") && !rails.cartBlocks.steeringAvailable()) key = "blocks-slide-passive";
                if (key.equals("blocks-spin") && !rails.cartBlocks.reverses()) key = "blocks-spin-forward";
            }
            if (sender instanceof Player) {
                List<Material> materials = java.util.Arrays.stream(line[1].split(", ")).map(name -> Material.matchMaterial(name.toUpperCase(Locale.ROOT).replace(' ', '_')))
                        .filter(java.util.Objects::nonNull).toList();
                sendBlocks(sender, key, materials, "");
            } else rails.lang.send(sender, key, "block", line[1]);
        }
    }
}
