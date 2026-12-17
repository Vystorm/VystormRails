package at.esoren.vystormrails.stats;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** The trip_seconds and trip_time placeholders (1.27.0). */
class TripTimeTest {
    @Test void notRidingIsEmpty() {
        assertEquals(-1, RailsPlaceholders.tripSeconds(0, 5_000));
        assertEquals("", RailsPlaceholders.tripTime(-1));
    }

    @Test void secondsCountFromBoarding() {
        assertEquals(0, RailsPlaceholders.tripSeconds(10_000, 10_400));
        assertEquals(75, RailsPlaceholders.tripSeconds(10_000, 85_999));
        assertEquals(0, RailsPlaceholders.tripSeconds(10_000, 9_000), "a clock step back never goes negative");
    }

    @Test void formatsMinutesAndHours() {
        assertEquals("0:00", RailsPlaceholders.tripTime(0));
        assertEquals("1:15", RailsPlaceholders.tripTime(75));
        assertEquals("59:59", RailsPlaceholders.tripTime(3599));
        assertEquals("1:00:05", RailsPlaceholders.tripTime(3605));
    }
}
