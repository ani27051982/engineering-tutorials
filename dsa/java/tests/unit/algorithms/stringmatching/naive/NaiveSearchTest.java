package unit.algorithms.stringmatching.naive;

import algorithms.stringmatching.naive.NaiveSearch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link NaiveSearch}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NaiveSearchTest {

    @Test
    void findsAllOverlappingMatches() {
        assertEquals(List.of(0, 1, 2, 3), NaiveSearch.naiveSearch("aaaaa", "aa"));
        assertEquals(List.of(0, 7), NaiveSearch.naiveSearch("abracadabra", "abra"));
    }

    @Test
    void edges() {
        assertEquals(List.of(0), NaiveSearch.naiveSearch("same", "same"));
        assertEquals(List.of(), NaiveSearch.naiveSearch("ab", "abc"));
        assertEquals(List.of(), NaiveSearch.naiveSearch("", "a"));
        assertEquals(List.of(), NaiveSearch.naiveSearch("hello", "xyz"));
        assertEquals(List.of(4), NaiveSearch.naiveSearch("hello", "o"));
    }

    @Test
    void caseSensitive() {
        assertEquals(List.of(1, 3), NaiveSearch.naiveSearch("Aa aA", "a"));
    }

    @Test
    void rejectsEmptyPattern() {
        assertThrows(IllegalArgumentException.class, () -> NaiveSearch.naiveSearch("abc", ""));
    }
}
