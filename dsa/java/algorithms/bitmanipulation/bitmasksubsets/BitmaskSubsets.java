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

    /**
     * Demo of subsets by bitmask: counting from 0 to 2^n - 1, bit i of the counter says whether
     * item i is in the subset. Shows the mask next to each subset, an edge case and a caught
     * error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.bitmanipulation.bitmasksubsets.BitmaskSubsets}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Subsets by bitmask ==");
        int[] items = {7, 8, 9};
        List<List<Integer>> all = bitmaskSubsets(items);
        for (int mask = 0; mask < all.size(); mask++) {
            // Pad the binary form to 3 digits; the rightmost bit is item 0.
            String bits = String.format("%3s", Integer.toBinaryString(mask)).replace(' ', '0');
            System.out.println("  mask " + bits + " -> " + all.get(mask));
        }
        System.out.println("bitmaskSubsets([1..10]).size() -> " + bitmaskSubsets(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10}).size() + " (2^10)");
        // Edge case: no items, one subset (mask 0).
        System.out.println("bitmaskSubsets([]) -> " + bitmaskSubsets(new int[0]));
        try {
            bitmaskSubsets(new int[MAX_ITEMS + 1]);
        } catch (IllegalArgumentException e) {
            System.out.println("bitmaskSubsets(" + (MAX_ITEMS + 1) + " items) -> error: " + e.getMessage());
        }
    }
}
