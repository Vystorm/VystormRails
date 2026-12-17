package at.esoren.vystormrails.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RailClockTest {
    @Test void givenEpochPlusOneHour_whenClockTime_thenUtcClock() {
        assertEquals("01:00:05 UTC", RailClock.clockTime(3_605_000L));
    }

    @Test void givenEpochPlusOneDay_whenTicketQuoteTime_thenUtcDateAndMinutes() {
        assertEquals("1970-01-02 00:01", RailClock.ticketQuoteTime(86_460_000L));
    }
}
