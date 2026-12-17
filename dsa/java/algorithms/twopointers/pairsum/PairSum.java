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

    /**
     * Demo of the two-pointer pair sum: in a sorted list, move the left pointer up when the sum
     * is too small and the right pointer down when it is too big. Shows a hit, a miss,
     * negatives, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.twopointers.pairsum.PairSum}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Pair sum (two pointers) ==");
        List<Integer> sorted = List.of(1, 2, 4, 7, 11, 15);
        System.out.println("pairSum(" + sorted + ", 15) -> " + pairSum(sorted, 15) + " (indices of 4 and 11)");
        System.out.println("pairSum(" + sorted + ", 100) -> " + pairSum(sorted, 100) + " (no pair)");
        System.out.println("pairSum([-5, -1, 0, 3, 8], 3) -> " + pairSum(List.of(-5, -1, 0, 3, 8), 3));
        // Edge case: one element cannot pair with itself.
        System.out.println("pairSum([5], 10) -> " + pairSum(List.of(5), 10));
        try {
            pairSum(null, 3);
        } catch (NullPointerException e) {
            System.out.println("pairSum(null, 3) -> error: NullPointerException (a list is required)");
        }
    }
}
