package algorithms.twopointers.threesum;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Three sum: every distinct value triplet that adds up to a target, by sorting and running
 * the two-pointer pair search once per first element. O(n^2) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class ThreeSum {

    private ThreeSum() {
        // static helpers only
    }

    /**
     * All distinct value triplets {@code [a, b, c]} taken from three different positions with
     * {@code a + b + c == target}.
     *
     * <p>Sort a copy. For each index {@code i} (skipping a value equal to the previous one, so
     * each first value is used once), look for pairs in {@code (i, n)} summing to
     * {@code target - nums[i]} with two pointers {@code lo = i + 1}, {@code hi = n - 1}: too small
     * moves {@code lo} right, too large moves {@code hi} left. After a hit, advance {@code lo}
     * past every copy of its value (and step {@code hi} in) so the same triplet is not reported
     * again. Each triplet comes out sorted ({@code a <= b <= c}) and the list in lexicographic
     * order, because {@code i} increases and, for fixed {@code i}, {@code lo} only increases.
     *
     * <p>O(n^2) time (O(n log n) sort + O(n) per {@code i}), O(n) for the sorted copy. Sums are
     * computed in {@code long}, so no overflow for {@code int} inputs.
     *
     * @param nums   the values (not modified)
     * @param target the sum to reach
     * @return the triplets, sorted; empty when fewer than three values
     */
    public static List<List<Integer>> threeSum(int[] nums, long target) {
        int[] a = nums.clone();
        Arrays.sort(a);
        List<List<Integer>> out = new ArrayList<>();
        for (int i = 0; i + 2 < a.length; i++) {
            if (i > 0 && a[i] == a[i - 1]) {
                continue; // same first value: every triplet it starts was already found
            }
            int lo = i + 1;
            int hi = a.length - 1;
            while (lo < hi) {
                long sum = (long) a[i] + a[lo] + a[hi];
                if (sum < target) {
                    lo++;
                } else if (sum > target) {
                    hi--;
                } else {
                    out.add(List.of(a[i], a[lo], a[hi]));
                    int value = a[lo];
                    while (lo < hi && a[lo] == value) {
                        lo++; // skip duplicates of the middle value
                    }
                    hi--;
                }
            }
        }
        return out;
    }

    /**
     * Demo of three-sum: sort, fix the first value, then find the other two with two pointers.
     * Shows duplicate triplets suppressed, a non-zero target, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.twopointers.threesum.ThreeSum}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Three sum ==");
        int[] nums = {-1, 0, 1, 2, -1, -4};
        // The two -1s could produce [-1, 0, 1] twice; skipping repeated values prevents that.
        System.out.println("threeSum(" + Arrays.toString(nums) + ", 0) -> " + threeSum(nums, 0));
        System.out.println("threeSum([1, 2, 3, 4, 5], 9) -> " + threeSum(new int[] {1, 2, 3, 4, 5}, 9));
        System.out.println("threeSum([0, 0, 0, 0], 0) -> " + threeSum(new int[] {0, 0, 0, 0}, 0) + " (reported once)");
        // Edge case: fewer than three values.
        System.out.println("threeSum([1, 2], 3) -> " + threeSum(new int[] {1, 2}, 3));
        try {
            threeSum(null, 0);
        } catch (NullPointerException e) {
            System.out.println("threeSum(null, 0) -> error: NullPointerException (an array is required)");
        }
    }
}
