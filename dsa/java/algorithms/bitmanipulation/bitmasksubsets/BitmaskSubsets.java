package algorithms.bitmanipulation.bitmasksubsets;

import java.util.ArrayList;
import java.util.List;

/**
 * All subsets by counting: the binary digits of {@code mask = 0 .. 2^n - 1} say which items are
 * in each subset. O(n * 2^n) time, no recursion.
 *
 * @author Animesh Kumar Dubey
 */
public final class BitmaskSubsets {

    /** Largest accepted input; 2^20 subsets is already about a million lists. */
    public static final int MAX_ITEMS = 20;

    private BitmaskSubsets() {
        // static helpers only
    }

    /**
     * Every subset of {@code items} in mask order: for {@code mask = 0, 1, ..., 2^n - 1}, the
     * subset holds {@code items[i]} for every set bit {@code i} ({@code (mask >> i) & 1}),
     * listed in index order. {@code [1, 2, 3]} gives {@code [], [1], [2], [1, 2], [3], [1, 3],
     * [2, 3], [1, 2, 3]}. Duplicates are not merged.
     *
     * <p>Each of the 2^n masks is decoded in O(n): O(n * 2^n) time, O(n * 2^n) for the output.
     * The size is checked before anything is generated.
     *
     * @param items the values (not modified), at most {@value #MAX_ITEMS}
     * @return all 2^n subsets
     * @throws IllegalArgumentException if there are more than {@value #MAX_ITEMS} items
     */
    public static List<List<Integer>> bitmaskSubsets(int[] items) {
        int n = items.length;
        if (n > MAX_ITEMS) {
            throw new IllegalArgumentException("at most " + MAX_ITEMS + " items, got " + n);
        }
        List<List<Integer>> out = new ArrayList<>(1 << n);
        for (int mask = 0; mask < (1 << n); mask++) { // < 2^n, so the full set 2^n - 1 is included
            List<Integer> subset = new ArrayList<>(Integer.bitCount(mask));
            for (int i = 0; i < n; i++) {
                if (((mask >> i) & 1) != 0) {
                    subset.add(items[i]);
                }
            }
            out.add(subset);
        }
        return out;
    }
}
