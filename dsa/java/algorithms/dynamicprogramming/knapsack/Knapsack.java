package algorithms.dynamicprogramming.knapsack;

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
     * @param weights  item weights, {@code >= 0}
     * @param values   item values, same length as {@code weights}
     * @param capacity knapsack capacity, {@code >= 0}
     * @return the maximum total value
     * @throws IllegalArgumentException on mismatched lengths or negative inputs
     */
    public static int knapsack(int[] weights, int[] values, int capacity) {
        if (weights.length != values.length) {
            throw new IllegalArgumentException("weights and values must have the same length");
        }
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0, got " + capacity);
        }
        int[] dp = new int[capacity + 1];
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
}
