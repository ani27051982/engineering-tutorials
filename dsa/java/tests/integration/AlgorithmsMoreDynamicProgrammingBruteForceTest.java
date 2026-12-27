package integration;

import algorithms.bitmanipulation.bitmasksubsets.BitmaskSubsets;
import algorithms.dynamicprogramming.editdistance.EditDistance;
import algorithms.dynamicprogramming.knapsack.Knapsack;
import algorithms.dynamicprogramming.longestcommonsubsequence.LongestCommonSubsequence;
import algorithms.dynamicprogramming.longestincreasingsubsequence.LongestIncreasingSubsequence;
import algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication;
import algorithms.greedy.activityselection.ActivitySelection;
import algorithms.greedy.fractionalknapsack.FractionalKnapsack;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DP and greedy answers checked against exhaustive search on small seeded inputs: LIS against
 * every subsequence (enumerated with the bitmask lesson), edit distance against a plain
 * recursion, matrix chain against every parenthesisation, activity selection against every
 * subset of activities, and fractional knapsack as an upper bound of the 0/1 knapsack.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsMoreDynamicProgrammingBruteForceTest {

    @Test
    void lisAgreesWithEverySubsequence() {
        Random random = new Random(61);
        for (int round = 0; round < 150; round++) {
            int[] nums = random.ints(random.nextInt(12), -4, 5).toArray();
            int[] indices = new int[nums.length];
            Arrays.setAll(indices, i -> i);
            int best = 0;
            for (List<Integer> chosen : BitmaskSubsets.bitmaskSubsets(indices)) {
                boolean increasing = true;
                for (int i = 1; i < chosen.size(); i++) {
                    increasing &= nums[chosen.get(i - 1)] < nums[chosen.get(i)];
                }
                if (increasing) {
                    best = Math.max(best, chosen.size());
                }
            }
            assertEquals(best, LongestIncreasingSubsequence.lisLength(nums), Arrays.toString(nums));
            assertEquals(best, LongestIncreasingSubsequence.lisSequence(nums).size());
        }
    }

    @Test
    void lisOfDistinctValuesEqualsLcsWithTheSortedValues() {
        Random random = new Random(62);
        for (int round = 0; round < 100; round++) {
            int[] nums = random.ints(0, 26).distinct().limit(random.nextInt(12)).toArray();
            StringBuilder a = new StringBuilder();
            for (int x : nums) {
                a.append((char) ('a' + x));
            }
            String sorted = a.chars().sorted().collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
            assertEquals(LongestCommonSubsequence.lcs(a.toString(), sorted), LongestIncreasingSubsequence.lisLength(nums));
        }
    }

    private static int editRecursive(String a, String b) {
        if (a.isEmpty()) {
            return b.length();
        }
        if (b.isEmpty()) {
            return a.length();
        }
        if (a.charAt(0) == b.charAt(0)) {
            return editRecursive(a.substring(1), b.substring(1));
        }
        return 1 + Math.min(editRecursive(a.substring(1), b.substring(1)),
                Math.min(editRecursive(a.substring(1), b), editRecursive(a, b.substring(1))));
    }

    @Test
    void editDistanceAgreesWithPlainRecursion() {
        Random random = new Random(63);
        for (int round = 0; round < 150; round++) {
            String a = random.ints(random.nextInt(7), 0, 3).collect(StringBuilder::new, (sb, x) -> sb.append((char) ('a' + x)), StringBuilder::append).toString();
            String b = random.ints(random.nextInt(7), 0, 3).collect(StringBuilder::new, (sb, x) -> sb.append((char) ('a' + x)), StringBuilder::append).toString();
            assertEquals(editRecursive(a, b), EditDistance.editDistance(a, b), a + " / " + b);
        }
    }

    private static long chainRecursive(int[] dims, int i, int j) {
        if (i == j) {
            return 0;
        }
        long best = Long.MAX_VALUE;
        for (int k = i; k < j; k++) {
            best = Math.min(best, chainRecursive(dims, i, k) + chainRecursive(dims, k + 1, j) + (long) dims[i - 1] * dims[k] * dims[j]);
        }
        return best;
    }

    @Test
    void matrixChainAgreesWithEveryParenthesisation() {
        Random random = new Random(64);
        for (int round = 0; round < 100; round++) {
            int[] dims = random.ints(2 + random.nextInt(7), 1, 30).toArray();
            assertEquals(chainRecursive(dims, 1, dims.length - 1), MatrixChainMultiplication.matrixChain(dims).cost(), Arrays.toString(dims));
        }
    }

    @Test
    void activitySelectionIsAsLargeAsTheBestCompatibleSubset() {
        Random random = new Random(65);
        for (int round = 0; round < 100; round++) {
            int n = random.nextInt(10);
            int[][] acts = new int[n][];
            int[] indices = new int[n];
            for (int i = 0; i < n; i++) {
                int start = random.nextInt(15);
                acts[i] = new int[] {start, start + random.nextInt(6)};
                indices[i] = i;
            }
            int best = 0;
            for (List<Integer> chosen : BitmaskSubsets.bitmaskSubsets(indices)) {
                List<int[]> sorted = chosen.stream().map(i -> acts[i]).sorted((x, y) -> x[1] != y[1] ? Integer.compare(x[1], y[1]) : Integer.compare(x[0], y[0])).toList();
                boolean compatible = true;
                for (int i = 1; i < sorted.size(); i++) {
                    compatible &= sorted.get(i)[0] >= sorted.get(i - 1)[1];
                }
                if (compatible) {
                    best = Math.max(best, chosen.size());
                }
            }
            assertEquals(best, ActivitySelection.activitySelection(acts).size());
        }
    }

    @Test
    void fractionalKnapsackBoundsTheZeroOneKnapsack() {
        Random random = new Random(66);
        for (int round = 0; round < 100; round++) {
            int n = random.nextInt(8);
            int[] weights = random.ints(n, 1, 10).toArray();
            int[] values = random.ints(n, 0, 20).toArray();
            int capacity = random.nextInt(25);
            long whole = Knapsack.knapsack(weights, values, capacity);
            double fractional = FractionalKnapsack.fractionalKnapsack(weights, values, capacity);
            assertTrue(fractional + 1e-9 >= whole, "fractional " + fractional + " < 0/1 " + whole);
        }
    }
}
