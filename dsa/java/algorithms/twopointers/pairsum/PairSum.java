package algorithms.twopointers.pairsum;

import java.util.List;

/**
 * Pair sum on a sorted list: two pointers moving toward each other from both ends. O(n) time,
 * O(1) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class PairSum {

    private PairSum() {
        // static helpers only
    }

    /**
     * Finds indices {@code i < j} with {@code sorted[i] + sorted[j] == target} in an ascending
     * list. O(n) time, O(1) space.
     *
     * <p>Why it works: if the sum is too small, {@code sorted[i]} cannot pair with anything at
     * or left of j (those are all {@code <= sorted[j]}), so i moves right; symmetrically, a sum
     * that is too big moves j left. No valid pair is ever skipped.
     *
     * @param sorted ascending values
     * @param target the sum to find
     * @return {@code [i, j]}, or an empty list if no pair exists
     */
    public static List<Integer> pairSum(List<Integer> sorted, int target) {
        int i = 0;
        int j = sorted.size() - 1;
        while (i < j) {
            long sum = (long) sorted.get(i) + sorted.get(j); // long: two large ints can overflow
            if (sum == target) {
                return List.of(i, j);
            }
            if (sum < target) {
                i++;
            } else {
                j--;
            }
        }
        return List.of();
    }
}
