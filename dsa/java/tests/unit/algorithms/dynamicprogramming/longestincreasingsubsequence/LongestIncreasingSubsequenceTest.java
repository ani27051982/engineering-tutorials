package unit.algorithms.dynamicprogramming.longestincreasingsubsequence;

import algorithms.dynamicprogramming.longestincreasingsubsequence.LongestIncreasingSubsequence;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link LongestIncreasingSubsequence}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LongestIncreasingSubsequenceTest {

    @Test
    void emptyAndSingle() {
        assertEquals(0, LongestIncreasingSubsequence.lisLength(new int[] {}));
        assertEquals(List.of(), LongestIncreasingSubsequence.lisSequence(new int[] {}));
        assertEquals(1, LongestIncreasingSubsequence.lisLength(new int[] {5}));
        assertEquals(List.of(5), LongestIncreasingSubsequence.lisSequence(new int[] {5}));
    }

    @Test
    void classicExampleGivesTheCanonicalSequence() {
        int[] nums = {10, 9, 2, 5, 3, 7, 101, 18};
        assertEquals(4, LongestIncreasingSubsequence.lisLength(nums));
        assertEquals(List.of(2, 5, 7, 101), LongestIncreasingSubsequence.lisSequence(nums));
    }

    @Test
    @DisplayName("equal values do not extend a strictly increasing subsequence")
    void strictlyIncreasing() {
        assertEquals(1, LongestIncreasingSubsequence.lisLength(new int[] {7, 7, 7, 7}));
        assertEquals(List.of(7), LongestIncreasingSubsequence.lisSequence(new int[] {7, 7, 7, 7}));
        assertEquals(3, LongestIncreasingSubsequence.lisLength(new int[] {1, 2, 2, 3}));
    }

    @Test
    void sortedReversedAndNegatives() {
        assertEquals(5, LongestIncreasingSubsequence.lisLength(new int[] {1, 2, 3, 4, 5}));
        assertEquals(List.of(5), LongestIncreasingSubsequence.lisSequence(new int[] {5, 4, 3, 2, 1}));
        assertEquals(List.of(-3, -1, 0), LongestIncreasingSubsequence.lisSequence(new int[] {-3, -1, -2, 0}));
    }

    @Test
    void doesNotMutateInput() {
        int[] nums = {3, 1, 2};
        LongestIncreasingSubsequence.lisLength(nums);
        LongestIncreasingSubsequence.lisSequence(nums);
        assertArrayEquals(new int[] {3, 1, 2}, nums);
    }

    @Test
    @DisplayName("on random input the sequence is increasing, has the reported length, and is a subsequence")
    void sequenceAgreesWithLength() {
        Random random = new Random(7);
        for (int round = 0; round < 200; round++) {
            int[] nums = random.ints(random.nextInt(15), -5, 6).toArray();
            List<Integer> seq = LongestIncreasingSubsequence.lisSequence(nums);
            assertEquals(LongestIncreasingSubsequence.lisLength(nums), seq.size());
            for (int i = 1; i < seq.size(); i++) {
                assertTrue(seq.get(i - 1) < seq.get(i));
            }
            int j = 0;
            for (int x : nums) {
                if (j < seq.size() && seq.get(j) == x) {
                    j++;
                }
            }
            assertEquals(seq.size(), j, "must be a subsequence");
        }
    }
}
