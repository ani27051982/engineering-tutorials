package algorithms.dynamicprogramming.longestincreasingsubsequence;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Longest strictly increasing subsequence (LIS): its length by patience sorting in
 * O(n log n), and one canonical subsequence by an O(n^2) DP.
 *
 * <p>A subsequence keeps the original order but may skip elements; "strictly" means equal
 * neighbours do not count, so {@code [7, 7, 7]} has an LIS of length 1.
 *
 * @author Animesh Kumar Dubey
 */
public final class LongestIncreasingSubsequence {

    private LongestIncreasingSubsequence() {
        // static helpers only
    }

    /**
     * Length of the longest strictly increasing subsequence, by patience sorting.
     * O(n log n) time, O(n) space.
     *
     * <p>Invariant: after reading a prefix, {@code tails[len]} is the smallest possible last
     * value of an increasing subsequence of length {@code len + 1} in that prefix. {@code tails}
     * is strictly increasing, so each new value finds its place with a binary search for the
     * first entry {@code >= x} (a lower bound): it either extends the longest subsequence or
     * lowers one tail, which can only help later values. Using "first entry {@code > x}" (an
     * upper bound) would let equal values extend a run and count non-strict subsequences.
     *
     * <p>The simpler O(n^2) DP ({@code len[i] = 1 + max len[j]} over {@code j < i} with
     * {@code nums[j] < nums[i]}) gives the same answer and is what {@link #lisSequence} uses.
     *
     * @param nums the sequence (not modified); may be empty
     * @return the LIS length, 0 for an empty array
     */
    public static int lisLength(int[] nums) {
        int[] tails = new int[nums.length];
        int size = 0;
        for (int x : nums) {
            int lo = 0;
            int hi = size;
            while (lo < hi) { // lower bound: first index with tails[index] >= x
                int mid = (lo + hi) >>> 1;
                if (tails[mid] < x) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            tails[lo] = x;
            if (lo == size) {
                size++;
            }
        }
        return size;
    }

    /**
     * The canonical longest strictly increasing subsequence: among all longest ones, the one
     * whose list of indices is lexicographically smallest. O(n^2) time, O(n) space.
     *
     * <ol>
     *   <li>{@code best[i]} = length of the longest increasing subsequence that STARTS at
     *       {@code i}, filled right to left: {@code 1 + max best[j]} over {@code j > i} with
     *       {@code nums[j] > nums[i]}.</li>
     *   <li>Walk left to right with {@code need = max(best)}: take index {@code i} when
     *       {@code best[i] == need} and {@code nums[i]} is larger than the last value taken,
     *       then decrement {@code need}. Taking the first index that can still finish a
     *       full-length subsequence is exactly what makes the index list smallest.</li>
     * </ol>
     * Rebuilding from the patience piles also gives a longest subsequence, but a different one
     * ({@code [2, 3, 7, 18]} instead of {@code [2, 5, 7, 101]} for
     * {@code [10, 9, 2, 5, 3, 7, 101, 18]}), so it is not used here.
     *
     * @param nums the sequence (not modified); may be empty
     * @return the canonical LIS values, empty for an empty array
     */
    public static List<Integer> lisSequence(int[] nums) {
        int n = nums.length;
        int[] best = new int[n];
        int need = 0;
        for (int i = n - 1; i >= 0; i--) {
            best[i] = 1;
            for (int j = i + 1; j < n; j++) {
                if (nums[j] > nums[i] && best[j] + 1 > best[i]) {
                    best[i] = best[j] + 1;
                }
            }
            need = Math.max(need, best[i]);
        }
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < n && need > 0; i++) {
            if (best[i] == need && (out.isEmpty() || nums[i] > out.get(out.size() - 1))) {
                out.add(nums[i]);
                need--;
            }
        }
        return out;
    }

    /**
     * Demo of the longest increasing subsequence: the length by patience sorting in
     * O(n log n), the canonical subsequence itself, the strictness rule for equal values, an
     * edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.dynamicprogramming.longestincreasingsubsequence.LongestIncreasingSubsequence}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Longest increasing subsequence ==");
        int[] nums = {10, 9, 2, 5, 3, 7, 101, 18};
        System.out.println("lisLength(" + Arrays.toString(nums) + ") -> " + lisLength(nums));
        // Several subsequences have length 4; the canonical one has the smallest index list.
        System.out.println("lisSequence(" + Arrays.toString(nums) + ") -> " + lisSequence(nums));
        // Strictly increasing: equal values cannot follow each other.
        System.out.println("lisLength([7, 7, 7]) -> " + lisLength(new int[] {7, 7, 7}) + ", lisSequence([3, 2, 1]) -> " + lisSequence(new int[] {3, 2, 1}));
        // Edge case: an empty array.
        System.out.println("lisLength([]) -> " + lisLength(new int[0]) + ", lisSequence([]) -> " + lisSequence(new int[0]));
        try {
            lisLength(null);
        } catch (NullPointerException e) {
            System.out.println("lisLength(null) -> error: NullPointerException (an array is required)");
        }
    }
}
