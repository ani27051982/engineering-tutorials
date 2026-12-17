package unit.algorithms.stringmatching.kmp;

import algorithms.stringmatching.kmp.KnuthMorrisPratt;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link KnuthMorrisPratt}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class KnuthMorrisPrattTest {

    @Test
    void prefixFunction() {
        assertArrayEquals(new int[] {}, KnuthMorrisPratt.prefixFunction(""));
        assertArrayEquals(new int[] {0}, KnuthMorrisPratt.prefixFunction("a"));
        assertArrayEquals(new int[] {0, 1, 2, 3}, KnuthMorrisPratt.prefixFunction("aaaa"));
        assertArrayEquals(new int[] {0, 0, 1, 2, 3, 0, 1}, KnuthMorrisPratt.prefixFunction("ababaca"));
        assertArrayEquals(new int[] {0, 1, 0, 1, 2, 2, 3}, KnuthMorrisPratt.prefixFunction("aabaaab"));
    }

    @Test
    void search() {
        assertEquals(List.of(10), KnuthMorrisPratt.kmpSearch("ABABDABACDABABCABAB", "ABABCABAB"));
        assertEquals(List.of(0, 1, 2, 3), KnuthMorrisPratt.kmpSearch("aaaaa", "aa"));
        assertEquals(List.of(0, 3), KnuthMorrisPratt.kmpSearch("aabaabaaab", "aabaa"));
        assertEquals(List.of(1, 3, 5), KnuthMorrisPratt.kmpSearch("banana", "a"));
    }

    @Test
    void edges() {
        assertEquals(List.of(), KnuthMorrisPratt.kmpSearch("ab", "abc"));
        assertEquals(List.of(), KnuthMorrisPratt.kmpSearch("", "a"));
        assertEquals(List.of(0), KnuthMorrisPratt.kmpSearch("same", "same"));
    }

    @Test
    void rejectsEmptyPattern() {
        assertThrows(IllegalArgumentException.class, () -> KnuthMorrisPratt.kmpSearch("abc", ""));
    }
}
