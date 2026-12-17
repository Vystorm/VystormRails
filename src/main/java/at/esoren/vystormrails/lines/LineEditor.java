package at.esoren.vystormrails.lines;

import at.esoren.vystormrails.RailsPlugin;
import at.esoren.vystormrails.menu.StationPicker;
import Vystorm.vystorm_core.compat.dialog.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Player;

/** A draft belongs to this dialog session. Only Save writes the timetable. Server thread only. Internal, not API. */
public final class LineEditor {
    private final RailsPlugin plugin;
    private final Player player;
    private final UUID world;
    private final List<TrainLine.Stop> stops = new ArrayList<>();
    private String id = "";
    private int cycle = 300;

    /** Internal, not API. */
    public LineEditor(RailsPlugin plugin, Player player) {
        this.plugin = plugin;
        this.player = player;
        world = player.getWorld().getUID();
    }

    private boolean valid(Player p) {
        return p.isOnline() && world.equals(p.getWorld().getUID()) && plugin.activeLines() != null
                && p.hasPermission("vystormrails.use") && p.hasPermission("vystormrails.train");
    }

    /** Internal, not API. */
    public void open() {
        if (!valid(player)) return;
        var lang = plugin.lang();
        var inputs = List.of(DialogInput.text("id", lang.component(player, "rails-line-id")).initial(id).maxLength(24).build(),
                DialogInput.text("cycle", lang.component(player, "rails-cycle")).initial(Integer.toString(cycle)).build());
        var next = new DialogButton(lang.component(player, "rails-next"), (p, response) -> {
            String name = response.getText("id").strip().toLowerCase(java.util.Locale.ROOT);
            int seconds = integer(response.getText("cycle"));
            if (!name.matches("[a-z0-9_-]{1,24}") || seconds < 30 || seconds > 86400) {
                lang.send(p, "line-timing"); open(); return;
            }
            if (plugin.activeLines().lineIds(player.getWorld()).contains(name)) {
                lang.send(p, "line-exists"); open(); return;
            }
            id = name; cycle = seconds; pick();
        });
        plugin.core().dialogs().open(plugin.owner, player, new DialogRequest(lang.component(player, "rails-lines"),
                List.of(), inputs, List.of(next), this::valid, () -> plugin.openNetwork(player)));
    }

    private static int integer(String value) {
        try { return Integer.parseInt(value.strip()); } catch (NumberFormatException e) { return -1; }
    }

    private void pick() {
        List<String> names = plugin.stationNames(player).stream().filter(n -> !n.contains("|") && n.length() <= 48
                && stops.stream().noneMatch(s -> s.station().equalsIgnoreCase(n))).toList();
        new StationPicker(plugin, player, names, (name, resume) -> offset(name), this::preview).open();
    }

    private void offset(String station) {
        if (!valid(player)) return;
        int min = stops.isEmpty() ? 0 : stops.getLast().offsetSeconds() + 1;
        plugin.core().dialogs().prompt(plugin.owner, player, station, plugin.lang().plain(player, "rails-offset", "min", min, "max", cycle - 1),
                Integer.toString(min), value -> {
                    int seconds = integer(value);
                    if (seconds < min || seconds >= cycle || (stops.isEmpty() && seconds == cycle - 1)) {
                        plugin.lang().send(player, "line-timing"); offset(station); return;
                    }
                    stops.add(new TrainLine.Stop(station, seconds)); preview();
                }, this::preview, this::valid);
    }

    private void preview() {
        if (!valid(player)) return;
        String schedule = String.join(" | ", stops.stream().map(s -> s.station() + " @" + s.offsetSeconds()).toList());
        var lang = plugin.lang();
        List<DialogButton> actions = new ArrayList<>();
        if (stops.size() < 16 && (stops.isEmpty() || stops.getLast().offsetSeconds() < cycle - 1))
            actions.add(new DialogButton(lang.component(player, "rails-add-stop"), (p, r) -> pick()));
        if (!stops.isEmpty()) actions.add(new DialogButton(lang.component(player, "rails-undo"), (p, r) -> { stops.removeLast(); preview(); }));
        if (stops.size() >= 2) actions.add(new DialogButton(lang.component(player, "rails-save-line"), (p, r) ->
                plugin.activeLines().command(p, "create " + id + " " + cycle + " " + schedule)));
        plugin.core().dialogs().open(plugin.owner, player, new DialogRequest(lang.component(player, "rails-lines"),
                List.of(DialogBody.plainMessage(lang.component(player, "line-preview", "line", id, "period", cycle, "stops", schedule))),
                List.of(), actions, this::valid, () -> plugin.openNetwork(player)));
    }

    /** Internal, not API. */
    public static List<String> suggest(String[] raw, List<String> names) {
        if (raw.length == 3) return List.of("commuter");
        if (raw.length == 4) return List.of("60", "300", "600");
        String stops = String.join(" ", Arrays.copyOfRange(raw, 4, raw.length));
        int pipe = stops.lastIndexOf('|');
        String before = stops.substring(0, pipe + 1), partial = stops.substring(pipe + 1);
        int start = stops.length() - raw[raw.length - 1].length();
        int min = 0;
        if (pipe >= 0) {
            int at = before.lastIndexOf('@');
            if (at < 0) return List.of();
            min = integer(before.substring(at + 1, pipe)) + 1;
        }
        if (min >= integer(raw[3])) return List.of();
        List<String> options = new ArrayList<>();
        for (String name : names) {
            String candidate = before + name + "@" + min;
            if (candidate.regionMatches(true, 0, stops, 0, stops.length())) options.add(candidate.substring(start));
            if (partial.matches(".*@[0-9]+") && partial.substring(0, partial.lastIndexOf('@')).equalsIgnoreCase(name))
                options.add(raw[raw.length - 1] + "|");
        }
        return options;
    }
}
