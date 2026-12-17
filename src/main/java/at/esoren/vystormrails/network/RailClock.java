package at.esoren.vystormrails.network;

/** Times shown to players (UTC clock times, ticket quote ends). Pure, any thread. Internal, not API. */
public final class RailClock {
    private RailClock() {}

    /** Day-ticket quote end as a plain UTC date and time ("2026-12-13 14:05"); the message adds "(UTC)" (1.26.1). Internal, not API. */
    public static String ticketQuoteTime(long millis) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneOffset.UTC)
                .format(java.time.Instant.ofEpochMilli(millis));
    }

    /** Internal, not API. */
    public static String clockTime(long millis) {
        return java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'").withZone(java.time.ZoneOffset.UTC)
                .format(java.time.Instant.ofEpochMilli(millis));
    }
}
