package at.esoren.vystormrails.network;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class StationNamesTest {
    @Test void givenSameNameInOtherCaseAndSpaces_whenArrived_thenTrue() {
        assertTrue(StationNames.arrived(" Central ", "central"));
    }

    @Test void givenBlankStation_whenArrived_thenFalse() {
        assertFalse(StationNames.arrived(" ", " "));
    }

    @Test void givenOneSwappedLetterPair_whenDifference_thenTwo() {
        assertEquals(2, StationNames.difference("Centarl", "Central"));
    }

    @Test void givenEmptyName_whenDifference_thenLengthOfOther() {
        assertEquals(4, StationNames.difference("", "Pier"));
    }

    @Test void givenFirstWordTyped_whenFareSuggestions_thenRestOfMatchingNames() {
        assertEquals(List.of("Harbor"), StationNames.fareSuggestions(List.of("Old Harbor", "Mine"), new String[] {"fare", "Old", ""}));
    }

    @Test void givenWholeNameTyped_whenFareSuggestions_thenAmounts() {
        assertEquals(List.of("off", "5", "10"), StationNames.fareSuggestions(List.of("Old Harbor"), new String[] {"fare", "Old", "Harbor", ""}));
    }
}
