package regression.algorithms;

import algorithms.slidingwindow.longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats;
import algorithms.slidingwindow.maxsumsubarray.MaxSumSubarray;
import algorithms.slidingwindow.minimumwindowsubstring.MinimumWindowSubstring;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named regressions for the sliding-window lessons.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class SlidingWindowNamedBugsTest {

    /** Starting the best sum at 0 returned 0 when every window is negative. */
    @Test
    void maxSumSubarrayAllNegative() {
        assertEquals(-7, MaxSumSubarray.maxSumSubarray(new int[] {-8, -7, -9}, 1));
    }

    /** An off-by-one loop bound never looked at the last window. */
    @Test
    void maxSumSubarrayIncludesTheLastWindow() {
        assertEquals(10, MaxSumSubarray.maxSumSubarray(new int[] {1, 1, 1, 5, 5}, 2));
    }

    /** Moving start back to an old occurrence reported "bba"-style windows for "abba". */
    @Test
    void startNeverMovesBackwards() {
        assertEquals("ab", LongestSubstringWithoutRepeats.longestSubstringWithoutRepeats("abba"));
    }

    /** Updating on {@code >=} returned the later window "kew" instead of "wke". */
    @Test
    void longestSubstringKeepsTheLeftmostOnTies() {
        assertEquals("wke", LongestSubstringWithoutRepeats.longestSubstringWithoutRepeats("pwwkew"));
        assertEquals("ab", LongestSubstringWithoutRepeats.longestSubstringWithoutRepeats("aab"));
    }

    /** Using a set of needed characters accepted "a" for t = "aa". */
    @Test
    void minimumWindowCountsMultiplicity() {
        assertEquals("", MinimumWindowSubstring.minimumWindowSubstring("a", "aa"));
    }

    /** Folding case matched "aA" for t = "ab" in "aAbB". */
    @Test
    void minimumWindowIsCaseSensitive() {
        assertEquals("aAb", MinimumWindowSubstring.minimumWindowSubstring("aAbB", "ab"));
    }
}
