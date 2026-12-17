package unit.algorithms.stringmatching.zalgorithm;

import algorithms.stringmatching.zalgorithm.ZAlgorithm;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link ZAlgorithm}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ZAlgorithmTest {

    @Test
    void zArray() {
        assertArrayEquals(new int[] {}, ZAlgorithm.zArray(""));
        assertArrayEquals(new int[] {1}, ZAlgorithm.zArray("a"));
        assertArrayEquals(new int[] {5, 4, 3, 2, 1}, ZAlgorithm.zArray("aaaaa"));
        assertArrayEquals(new int[] {7, 1, 0, 0, 3, 1, 0}, ZAlgorithm.zArray("aabxaab"));
        assertArrayEquals(new int[] {5, 0, 0, 0, 0}, ZAlgorithm.zArray("abcde"));
    }

    @Test
    void search() {
        assertEquals(List.of(1, 3, 5), ZAlgorithm.zSearch("banana", "a"));
        assertEquals(List.of(0, 1, 2, 3), ZAlgorithm.zSearch("aaaaa", "aa"));
        assertEquals(List.of(), ZAlgorithm.zSearch("ab", "abc"));
        assertEquals(List.of(), ZAlgorithm.zSearch("", "a"));
        assertEquals(List.of(0), ZAlgorithm.zSearch("same", "same"));
    }

    @Test
    @DisplayName("text may contain any character, including the usual separator $")
    void noSeparatorNeeded() {
        assertEquals(List.of(0, 2), ZAlgorithm.zSearch("$a$a", "$a"));
    }

    @Test
    void rejectsEmptyPattern() {
        assertThrows(IllegalArgumentException.class, () -> ZAlgorithm.zSearch("abc", ""));
    }
}
