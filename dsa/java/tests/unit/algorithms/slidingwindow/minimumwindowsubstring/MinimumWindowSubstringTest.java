package unit.algorithms.slidingwindow.minimumwindowsubstring;

import algorithms.slidingwindow.minimumwindowsubstring.MinimumWindowSubstring;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link MinimumWindowSubstring}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MinimumWindowSubstringTest {

    private static String window(String s, String t) {
        return MinimumWindowSubstring.minimumWindowSubstring(s, t);
    }

    @Test
    void classic() {
        assertEquals("BANC", window("ADOBECODEBANC", "ABC"));
    }

    @Test
    void emptyInputs() {
        assertEquals("", window("abc", ""));
        assertEquals("", window("", "a"));
        assertEquals("", window("", ""));
    }

    @Test
    void wholeStringAndSingleCharacter() {
        assertEquals("a", window("a", "a"));
        assertEquals("abc", window("abc", "cba"));
    }

    @Test
    @DisplayName("characters of t count with multiplicity")
    void multiplicity() {
        assertEquals("", window("a", "aa"));
        assertEquals("aa", window("baab", "aa"));
    }

    @Test
    void caseSensitiveAndLeftmostOnTies() {
        assertEquals("aAb", window("aAbB", "ab"));
        assertEquals("ab", window("abab", "ab"));
    }
}
