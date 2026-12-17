package at.esoren.vystormrails;

import at.esoren.vystormrails.network.Network;
import at.esoren.vystormrails.signs.RailSign;
import at.esoren.vystormrails.signs.SignText;
import at.esoren.vystormrails.track.Track;
import at.esoren.vystormrails.track.TrackLookup;
import static at.esoren.vystormrails.RailsFlags.Key.*;
import static at.esoren.vystormrails.track.Track.isRail;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;

/**
 * Rail signs: the sign cache, reading signs next to a rail, checking new signs, and keeping the map up to date
 * when blocks break or are placed. Split out of {@link RailsPlugin}; the cache stays there. Server thread (Folia: the
 * block's region thread) only.
 */
final class RailSigns {
    private final RailsPlugin rails;

    RailSigns(RailsPlugin rails) { this.rails = rails; }

    /** Signs for a rail: two blocks below it, or on a side of the block that carries it. */
    List<RailSign> signs(Block rail) {
        return rails.signsOff ? List.of() : signs(rail, false);
    }

    void indexSign(Block block) {
        Block rail = RailsPlugin.railForSign(block);
        if (rail == null || !TrackLookup.loaded(rails.work(), rail) || !isRail(rail.getType())) return;
        sign(block).filter(sign -> sign.kind() == RailSign.Kind.STATION).ifPresent(sign ->
                rails.network(rail.getWorld()).station(new Network.Station(sign.text(), rail.getX(), rail.getY(), rail.getZ())));
    }

    List<RailSign> actingSigns(Block rail) {
        return signs(rail, true);
    }

    List<RailSign> signs(Block rail, boolean acting) {
        if (acting && rails.signsOff) return List.of();   // signs.enabled false (1.21.0): no sign acts on carts
        List<RailSign> found = new ArrayList<>(1);
        Block support = rail.getRelative(BlockFace.DOWN);
        addSign(found, support.getRelative(BlockFace.DOWN), acting);
        for (BlockFace face : new BlockFace[] {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST}) {
            Block side = support.getRelative(face);
            if (TrackLookup.loaded(rails.work(), side) && side.getBlockData() instanceof org.bukkit.block.data.type.WallSign wall && wall.getFacing() == face) addSign(found, side, acting);
        }
        return found;
    }

    void addSign(List<RailSign> found, Block block, boolean acting) {
        sign(block).filter(sign -> !acting || rails.flags.allowed(RAIL_SIGNS, block.getLocation())).ifPresent(found::add);
    }

    Optional<RailSign> sign(Block block) {
        if (!TrackLookup.loaded(rails.work(), block)) return Optional.empty();
        RailsPlugin.SignKey key = RailsPlugin.SignKey.of(rails.core.compat().platform(), block);
        Optional<RailSign> cached = rails.signCache.get(key);
        if (cached != null) return cached;
        Optional<RailSign> parsed = Optional.empty();
        if (rails.core.compat().platform().getState(block, false) instanceof Sign sign) {
            String[] text = SignText.plainLines(sign.getSide(Side.FRONT));
            String first = text[0].strip();
            boolean old = rails.acceptedHeaders != null && rails.acceptedHeaders.contains(first);
            if (old) rails.oldSigns.add(key);
            if (!old && rails.oldSigns != null) rails.oldSigns.remove(key);
            parsed = Optional.ofNullable(RailSign.parse(old ? first : rails.header, text));
        }
        if (rails.signCache.size() > 50_000) rails.signCache.clear();
        rails.signCache.put(key, parsed);
        return parsed;
    }

    /** A sign was written (SignChangeEvent, MONITOR): checks rail signs and tells the writer what they do. */
    void signChange(SignChangeEvent event) {
        rails.signCache.remove(RailsPlugin.SignKey.of(rails.core.compat().platform(), event.getBlock()));
        if (rails.signsOff) return;
        String first = PlainTextComponentSerializer.plainText().serialize(Optional.ofNullable(SignText.line(event, 0)).orElse(Component.empty())).strip();
        if (!rails.header.equalsIgnoreCase(first) && !rails.acceptedHeaders.contains(first)) return;
        Player player = event.getPlayer();
        if (!player.hasPermission("vystormrails.sign")) {
            event.setCancelled(true);
            rails.lang.send(player, "sign-denied");
            return;
        }
        String[] text = new String[4];
        for (int i = 0; i < 4; i++) text[i] = PlainTextComponentSerializer.plainText().serialize(Optional.ofNullable(SignText.line(event, i)).orElse(Component.empty()));
        Block rail = RailsPlugin.railForSign(event.getBlock());
        if (event.getSide() == Side.BACK || rail == null || !isRail(rail.getType())) {
            rails.lang.send(player, "rail-sign-placement");
            return;
        }
        text[0] = rails.header;
        RailSign sign = RailSign.parse(rails.header, text);
        String action = text[1].strip().toLowerCase(Locale.ROOT);
        if (action.equals("switch") || action.equals("junction")) {
            for (int i = 2; i < 4; i++) for (String rule : text[i].split("[,;]")) {
                if (rule.isBlank()) continue;
                int colon = rule.lastIndexOf(':');
                if (colon < 1 || rule.substring(0, colon).isBlank() || Track.direction(rule.substring(colon + 1)) == null) {
                    event.setCancelled(true);
                    rails.lang.send(player, "rail-sign-value", "line", i + 1, "value", rule, "syntax", "Central:e, *:w");
                    return;
                }
            }
        }
        if (sign == null) {
            String syntax = switch (action) {
                case "speed" -> "60km/h | reset";
                case "station", "halt" -> "0–600 s";
                case "dest", "destination" -> "Central";
                case "freight", "cargo" -> "load | unload | both [n/e/s/w]";
                default -> null;
            };
            if (syntax == null) rails.lang.send(player, "sign-invalid");
            else {
                int line = (action.equals("freight") || action.equals("cargo"))
                        && RailSign.parse(rails.header, new String[]{rails.header, action, text[2], ""}) != null ? 4 : 3;
                rails.lang.send(player, "rail-sign-value", "line", line, "value", text[line-1], "syntax", line == 4 ? "0–60 s" : syntax);
            }
            return;
        }
        SignText.line(rails.core.compat().platform(), event, 0, rails.lang.component(player, "sign-header", "header", rails.header));
        if (sign.kind() == RailSign.Kind.STATION)
            rails.network(rail.getWorld()).station(new Network.Station(sign.text(), rail.getX(), rail.getY(), rail.getZ()));
        if (sign.kind() == RailSign.Kind.STATION || sign.kind() == RailSign.Kind.FREIGHT) {
            RailSign.Kind conflict = sign.kind() == RailSign.Kind.STATION ? RailSign.Kind.FREIGHT : RailSign.Kind.STATION;
            if (signs(rail).stream().anyMatch(other -> other.kind() == conflict)) rails.lang.send(player, "rail-stop-conflict");
        }
        if (sign.kind() == RailSign.Kind.FREIGHT) {
            var inventory = new CartRouting(rails).freightContainer(rail, sign.direction());
            if (inventory == null) rails.lang.send(player, "rail-no-container");
            else {
                if (!sign.text().equals("unload") && java.util.Arrays.stream(inventory.getStorageContents()).allMatch(stack -> stack == null || stack.getAmount() == 0)) rails.lang.send(player, "rail-container-empty");
                if (!sign.text().equals("load") && java.util.Arrays.stream(inventory.getStorageContents())
                        .allMatch(stack -> stack != null && stack.getAmount() >= Math.min(inventory.getMaxStackSize(), stack.getMaxStackSize())))
                    rails.lang.send(player, "rail-container-full");
            }
            if (inventory != null && inventory.getLocation() != null) {
                Location at = inventory.getLocation();
                rails.lang.send(player, "rail-container", "container", inventory.getType().name(), "position",
                        at.getBlockX() + ", " + at.getBlockY() + ", " + at.getBlockZ());
            }
        }
        String detail = switch (sign.kind()) {
            case STATION -> " " + sign.text() + " " + (sign.direction() == null ? "→" : sign.direction().name()) + " (" + sign.seconds() + " s, 0–600 s)";
            case FREIGHT -> " " + (sign.text().equals("both") ? "unload → load" : sign.text()) + " ≤ " + Math.clamp(rails.getConfig().getInt("freight.items-per-stop", 256), 1, 3456) + " (" + sign.seconds() + " s, 0–60 s)";
            default -> "";
        };
        rails.lang.send(player, "sign-created", "action", sign.kind().name().toLowerCase(Locale.ROOT) + detail);
        Block changed = event.getBlock();
        rails.tasks.region(changed.getLocation(), () -> rails.signCache.remove(RailsPlugin.SignKey.of(rails.core.compat().platform(), changed)));
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        RailsPlugin.SignKey broken = RailsPlugin.SignKey.of(rails.core.compat().platform(), block);
        rails.signCache.remove(broken);
        rails.oldSigns.remove(broken);
        if (isRail(block.getType())) {
            boolean surviving = false;
            World world = block.getWorld();
            for (int y = world.getMinHeight(); y < world.getMaxHeight() && !surviving; y++)
                surviving = y != block.getY() && isRail(world.getBlockAt(block.getX(), y, block.getZ()).getType());
            if (!surviving) rails.network(world).remove(block.getX(), block.getZ());
            rails.routes.clear();
        }
        Block rail = RailsPlugin.railForSign(block);
        if (rail != null) rails.tasks.region(block.getLocation(), () -> {
            rails.signCache.remove(RailsPlugin.SignKey.of(rails.core.compat().platform(), block));
            if (!TrackLookup.loaded(rails.work(), rail)) return;
            Network directory = rails.network(rail.getWorld());
            for (RailSign remaining : signs(rail, false)) if (remaining.kind() == RailSign.Kind.STATION) {
                directory.station(new Network.Station(remaining.text(), rail.getX(), rail.getY(), rail.getZ()));
                return;
            }
            directory.removeStation(rail.getX(), rail.getY(), rail.getZ());
        });
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlock();
        rails.signCache.remove(RailsPlugin.SignKey.of(rails.core.compat().platform(), block));
        if (isRail(block.getType())) { rails.network(block.getWorld()).add(block.getX(), block.getZ()); rails.routes.clear(); }
    }
}
