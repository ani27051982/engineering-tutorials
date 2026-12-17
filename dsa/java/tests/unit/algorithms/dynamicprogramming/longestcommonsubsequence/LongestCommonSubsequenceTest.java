package unit.algorithms.dynamicprogramming.longestcommonsubsequence;

import algorithms.dynamicprogramming.longestcommonsubsequence.LongestCommonSubsequence;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link LongestCommonSubsequence}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LongestCommonSubsequenceTest {

    @Test
    void longestCommonSubsequence() {
        assertEquals(3, LongestCommonSubsequence.lcs("abcde", "ace"));
        assertEquals(0, LongestCommonSubsequence.lcs("abc", "def"));
        assertEquals(0, LongestCommonSubsequence.lcs("", "abc"));
        assertEquals(4, LongestCommonSubsequence.lcs("AGGTAB", "GXTXAYB"));
    }
}
