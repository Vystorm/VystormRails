package at.esoren.vystormrails.network;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Comparing station names: arrival, typo distance and fare-command suggestions. Pure, any thread. Internal, not API. */
public final class StationNames {
    private StationNames() {}

    /** True when a station with this name is the destination (names ignore case and surrounding spaces). Internal, not API. */
    public static boolean arrived(String station, String destination) {
        return station != null && destination != null && !station.isBlank() && station.strip().equalsIgnoreCase(destination.strip());
    }

    /** Internal, not API. */
    public static List<String> fareSuggestions(List<String> names, String[] raw) {
        String entered = String.join(" ", java.util.Arrays.copyOfRange(raw, 1, raw.length - 1));
        String start = entered.isEmpty() ? "" : entered + " ";
        List<String> options = new ArrayList<>();
        for (String name : names) {
            if (name.regionMatches(true, 0, start, 0, start.length())) options.add(name.substring(start.length()));
            if (name.equalsIgnoreCase(entered)) options.addAll(List.of("off", "5", "10"));
        }
        return options;
    }

    /** Internal, not API. */
    public static int difference(String a, String b) {
        a = a.toLowerCase(Locale.ROOT); b = b.toLowerCase(Locale.ROOT);
        int[] row = new int[b.length() + 1];
        for (int j = 0; j < row.length; j++) row[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j < row.length; j++) {
                int previous = row[j];
                row[j] = Math.min(Math.min(row[j-1], previous) + 1, diagonal + (a.charAt(i-1) == b.charAt(j-1) ? 0 : 1));
                diagonal = previous;
            }
        }
        return row[b.length()];
    }
}
