package algorithms.slidingwindow.maxsumsubarray;

import java.util.Arrays;

/**
 * Maximum sum of a fixed-size window: slide a window of exactly k elements across the array,
 * updating its sum in O(1) per step. O(n) time, O(1) extra space.
 *
 * @author Animesh Kumar Dubey
 */
public final class MaxSumSubarray {

    private MaxSumSubarray() {
        // static helpers only
    }

    /**
     * Largest sum over all windows of exactly {@code k} consecutive elements.
     *
     * <p>Sum the first {@code k} values; then for each next index {@code i} add {@code nums[i]}
     * (entering) and subtract {@code nums[i - k]} (leaving). The best starts at the first
     * window's sum, not at 0, so all-negative input works. There are {@code n - k + 1} windows;
     * the loop runs to {@code i = n - 1} inclusive so the last one counts.
     * O(n) time instead of O(n * k) for re-summing every window; O(1) extra space.
     *
     * @param nums the values (not modified); negatives allowed
     * @param k    window size, {@code 1 <= k <= nums.length}
     * @return the largest window sum ({@code long}, so no overflow)
     * @throws IllegalArgumentException if {@code k} is out of range (always for empty input)
     */
    public static long maxSumSubarray(int[] nums, int k) {
        if (k < 1 || k > nums.length) {
            throw new IllegalArgumentException("k must be in 1.." + nums.length + ", got " + k);
        }
        long window = 0;
        for (int i = 0; i < k; i++) {
            window += nums[i];
        }
        long best = window;
        for (int i = k; i < nums.length; i++) {
            window += nums[i] - (long) nums[i - k];
            best = Math.max(best, window);
        }
        return best;
    }

    /**
     * Demo of the fixed-size sliding window: the largest sum of k consecutive values, updating
     * the window sum in O(1) per step instead of re-adding k values. Shows negatives, the
     * {@code long} sum, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.slidingwindow.maxsumsubarray.MaxSumSubarray}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Maximum sum subarray of size k ==");
        int[] nums = {2, 1, 5, 1, 3, 2};
        // Slide right by one: add the value entering the window, subtract the one leaving it.
        System.out.println("maxSumSubarray(" + Arrays.toString(nums) + ", k = 3) -> " + maxSumSubarray(nums, 3) + " (5 + 1 + 3)");
        System.out.println("maxSumSubarray([-4, -2, -7, -1], k = 2) -> " + maxSumSubarray(new int[] {-4, -2, -7, -1}, 2) + " (all negative)");
        int big = Integer.MAX_VALUE;
        System.out.println("maxSumSubarray([MAX, MAX, MAX], k = 3) -> " + maxSumSubarray(new int[] {big, big, big}, 3) + " (no int overflow)");
        // Edge case: k = n is the whole array.
        System.out.println("maxSumSubarray(" + Arrays.toString(nums) + ", k = 6) -> " + maxSumSubarray(nums, 6));
        try {
            maxSumSubarray(nums, 7);
        } catch (IllegalArgumentException e) {
            System.out.println("maxSumSubarray(k = 7) -> error: " + e.getMessage());
        }
    }
}
