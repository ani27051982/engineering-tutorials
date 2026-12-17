package algorithms.greedy.fractionalknapsack;

import java.util.Arrays;
import java.util.stream.IntStream;

/**
 * Fractional knapsack: fill a capacity with items that may be cut, maximising value. Greedy by
 * value per unit of weight is optimal here (unlike the 0/1 knapsack). O(n log n) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class FractionalKnapsack {

    private FractionalKnapsack() {
        // static helpers only
    }

    /**
     * Maximum total value when any fraction of an item may be taken.
     *
     * <p>Sort items by value/weight ratio, best first, and take as much of each as still fits;
     * only the last item taken may be cut. Exchange argument: replacing any amount of a
     * lower-ratio item by the same weight of a higher-ratio one never lowers the value.
     *
     * <p>Ratios are compared by cross-multiplication ({@code v_i * w_j} vs {@code v_j * w_i} in
     * {@code long}) so no floating-point rounding can reorder them; ties keep the lower index
     * first (the total does not depend on it). Only the final sum is a {@code double}.
     * O(n log n) time, O(n) space.
     *
     * @param weights  positive item weights (not modified)
     * @param values   non-negative item values, same length as {@code weights}
     * @param capacity the knapsack capacity, {@code >= 0}
     * @return the best total value ({@code 0.0} for no items or capacity 0)
     * @throws IllegalArgumentException if the lengths differ, {@code capacity < 0}, a weight is
     *                                  {@code <= 0} or a value is {@code < 0}
     */
    public static double fractionalKnapsack(int[] weights, int[] values, long capacity) {
        if (weights.length != values.length) {
            throw new IllegalArgumentException("weights and values differ in length");
        }
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0, got " + capacity);
        }
        for (int i = 0; i < weights.length; i++) {
            if (weights[i] <= 0 || values[i] < 0) {
                throw new IllegalArgumentException("weights must be > 0 and values >= 0 (item " + i + ")");
            }
        }
        Integer[] order = IntStream.range(0, weights.length).boxed().toArray(Integer[]::new);
        // Higher ratio first: i before j when v_i / w_i > v_j / w_j, i.e. v_i * w_j > v_j * w_i.
        // Arrays.sort on objects is stable, so equal ratios keep index order.
        Arrays.sort(order, (i, j) -> Long.compare((long) values[j] * weights[i], (long) values[i] * weights[j]));
        double total = 0.0;
        long room = capacity;
        for (int i : order) {
            if (room == 0) {
                break;
            }
            long take = Math.min(weights[i], room);
            total += (double) values[i] * take / weights[i]; // floating division: 10 * 1 / 3 is 3.33...
            room -= take;
        }
        return total;
    }

    /**
     * Demo of the fractional knapsack: greedy by value/weight ratio, cutting only the last item
     * taken. Compares with the 0/1 version, then an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.greedy.fractionalknapsack.FractionalKnapsack}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Fractional knapsack ==");
        int[] weights = {10, 20, 30};
        int[] values = {60, 100, 120};
        System.out.println("weights " + Arrays.toString(weights) + ", values " + Arrays.toString(values) + " (ratios 6, 5, 4)");
        // Take items 0 and 1 whole (30 kg, 160), then 20/30 of item 2 (80): 240. The 0/1 knapsack
        // cannot split item 2 and gets only 220.
        System.out.println("fractionalKnapsack(capacity 50) -> " + fractionalKnapsack(weights, values, 50));
        System.out.println("fractionalKnapsack(capacity 100) -> " + fractionalKnapsack(weights, values, 100) + " (everything fits)");
        // Edge case: capacity 0.
        System.out.println("fractionalKnapsack(capacity 0) -> " + fractionalKnapsack(weights, values, 0));
        try {
            fractionalKnapsack(weights, values, -1);
        } catch (IllegalArgumentException e) {
            System.out.println("fractionalKnapsack(capacity -1) -> error: " + e.getMessage());
        }
    }
}
