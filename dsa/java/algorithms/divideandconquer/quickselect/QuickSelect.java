package algorithms.divideandconquer.quickselect;

import java.util.Arrays;

/**
 * Quickselect: the k-th smallest value without sorting everything, by partitioning like
 * quicksort but continuing into one side only. O(n) average, O(n^2) worst case.
 *
 * @author Animesh Kumar Dubey
 */
public final class QuickSelect {

    private QuickSelect() {
        // static helpers only
    }

    /**
     * The k-th smallest value, with {@code k} 1-based ({@code k = 1} is the minimum,
     * {@code k = n} the maximum). Duplicates count separately, so the answer always equals
     * {@code sorted(items)[k - 1]}.
     *
     * <p>Works on a copy. Each round partitions {@code a[lo..hi]} with the Lomuto scheme and the
     * LAST element as pivot: values smaller than the pivot move to the front, then the pivot is
     * swapped into its final sorted position {@code p}. If {@code p} is the target index we are
     * done; otherwise only the side containing the target is kept. Because a round always fixes
     * the pivot in place and shrinks the range, all-equal input still terminates (in O(n^2)).
     *
     * <p>Average O(n) time (n + n/2 + n/4 + ...), O(n^2) worst case (e.g. sorted input with a
     * last-element pivot); a random pivot makes the worst case unlikely and median of medians
     * makes it O(n) guaranteed. O(n) space for the copy, O(1) besides it (iterative loop).
     *
     * @param items the values (not modified)
     * @param k     1-based rank, {@code 1 <= k <= items.length}
     * @return the k-th smallest value
     * @throws IllegalArgumentException if {@code k} is out of range (always for empty input)
     */
    public static int quickselect(int[] items, int k) {
        if (k < 1 || k > items.length) {
            throw new IllegalArgumentException("k must be in 1.." + items.length + ", got " + k);
        }
        int[] a = items.clone();
        int target = k - 1;
        int lo = 0;
        int hi = a.length - 1;
        while (true) {
            int pivot = a[hi];
            int store = lo;
            for (int i = lo; i < hi; i++) {
                if (a[i] < pivot) {
                    swap(a, i, store++);
                }
            }
            swap(a, store, hi); // a[lo..store) < pivot = a[store] <= a(store..hi]
            if (store == target) {
                return a[store];
            } else if (store < target) {
                lo = store + 1;
            } else {
                hi = store - 1;
            }
        }
    }

    private static void swap(int[] a, int i, int j) {
        int t = a[i];
        a[i] = a[j];
        a[j] = t;
    }

    /**
     * Demo of quickselect: the k-th smallest value (median, minimum, maximum) without sorting
     * the whole array, duplicates counted separately, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.divideandconquer.quickselect.QuickSelect}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Quickselect ==");
        int[] items = {7, 10, 4, 3, 20, 15};
        System.out.println("items " + Arrays.toString(items) + " (sorted: [3, 4, 7, 10, 15, 20])");
        // After each partition the pivot is in its final place; recurse only into the side holding k.
        System.out.println("quickselect(k = 3) -> " + quickselect(items, 3));
        System.out.println("quickselect(k = 1) -> " + quickselect(items, 1) + " (minimum), quickselect(k = 6) -> " + quickselect(items, 6) + " (maximum)");
        System.out.println("items afterwards -> " + Arrays.toString(items) + " (it works on a copy)");
        System.out.println("quickselect([5, 1, 5, 5, 2], k = 4) -> " + quickselect(new int[] {5, 1, 5, 5, 2}, 4) + " (duplicates count separately)");
        // Edge case: a single element is every order statistic.
        System.out.println("quickselect([9], k = 1) -> " + quickselect(new int[] {9}, 1));
        try {
            quickselect(items, 7);
        } catch (IllegalArgumentException e) {
            System.out.println("quickselect(k = 7) -> error: " + e.getMessage());
        }
    }
}
