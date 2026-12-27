package algorithms.dynamicprogramming.knapsack;

import java.util.Arrays;

/**
 * 0/1 knapsack: choose items, each at most once, with total weight within a capacity and the
 * largest total value. O(n * capacity) time, O(capacity) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class Knapsack {

    private Knapsack() {
        // static helpers only
    }

    /**
     * Maximum total value of items (each used at most once) whose weights sum to at most
     * {@code capacity}. O(n * capacity) time, O(capacity) space.
     *
     * <p>{@code dp[c]} = best value with capacity c using the items seen so far. The inner loop
     * runs capacity <em>downwards</em> so {@code dp[c - w]} still holds the value from before
     * this item was considered; running upwards would let one item be taken many times (that
     * is the unbounded knapsack).
     *
     * <p>The table holds {@code long}s: values that each fit in an {@code int} can add up to more
     * than an {@code int} holds. An array has fewer than 2^31 items, each worth less than 2^31, so
     * a {@code long} total (below 2^62) can never overflow.
     *
     * @param weights  item weights, {@code >= 0}
     * @param values   item values, same length as {@code weights}
     * @param capacity knapsack capacity, {@code >= 0}
     * @return the maximum total value
     * @throws IllegalArgumentException on mismatched lengths or negative inputs
     */
    public static long knapsack(int[] weights, int[] values, int capacity) {
        if (weights.length != values.length) {
            throw new IllegalArgumentException("weights and values must have the same length");
        }
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0, got " + capacity);
        }
        long[] dp = new long[capacity + 1];
        for (int item = 0; item < weights.length; item++) {
            int w = weights[item];
            if (w < 0) {
                throw new IllegalArgumentException("weights must be >= 0, got " + w);
            }
            for (int c = capacity; c >= w; c--) {
                dp[c] = Math.max(dp[c], dp[c - w] + values[item]);
            }
        }
        return dp[capacity];
    }

    /**
     * Demo of the 0/1 knapsack: the best value when each item is taken whole or not at all,
     * how the answer changes with capacity, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.dynamicprogramming.knapsack.Knapsack}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== 0/1 knapsack ==");
        int[] weights = {1, 3, 4, 5};
        int[] values = {1, 4, 5, 7};
        System.out.println("weights " + Arrays.toString(weights) + ", values " + Arrays.toString(values));
        // The 1-D table is filled with capacity running DOWN, so each item is used at most once.
        // At capacity 7, greedy by value/weight would take the weight-5 item (ratio 1.4) and end
        // with 8; the DP finds weights 3 + 4 for 9.
        for (int capacity : new int[] {4, 7, 13}) {
            System.out.println("knapsack(capacity " + capacity + ") -> " + knapsack(weights, values, capacity));
        }
        // Edge case: capacity 0 fits nothing.
        System.out.println("knapsack(capacity 0) -> " + knapsack(weights, values, 0));
        try {
            knapsack(new int[] {1, 2}, new int[] {5}, 10);
        } catch (IllegalArgumentException e) {
            System.out.println("knapsack(2 weights, 1 value) -> error: " + e.getMessage());
        }
    }
}
