package unit.algorithms.slidingwindow.longestsubstringwithoutrepeats;

import algorithms.slidingwindow.longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link LongestSubstringWithoutRepeats}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LongestSubstringWithoutRepeatsTest {

    private static String longest(String s) {
        return LongestSubstringWithoutRepeats.longestSubstringWithoutRepeats(s);
    }

    @Test
    void classic() {
        assertEquals("abc", longest("abcabcbb"));
        assertEquals("b", longest("bbbbb"));
    }

    @Test
    void emptyAndAllDistinct() {
        assertEquals("", longest(""));
        assertEquals("abcdef", longest("abcdef"));
    }

    @Test
    @DisplayName("start never moves backwards to an occurrence outside the window")
    void startNeverMovesBack() {
        assertEquals("ab", longest("abba"));
        assertEquals("vdf", longest("dvdf"));
    }

    @Test
    @DisplayName("ties keep the leftmost window")
    void leftmostOnTies() {
        assertEquals("wke", longest("pwwkew"));
        assertEquals("ab", longest("aab"));
    }

    @Test
    void caseSensitiveAndSpaces() {
        assertEquals("Aa", longest("Aa"));
        assertEquals("a b", longest("a b b"));
    }
}
