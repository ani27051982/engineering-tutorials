package algorithms.backtracking.subsets;

import java.util.ArrayList;
import java.util.List;

/**
 * All subsets (the power set) by backtracking, in pre-order. O(n * 2^n) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class Subsets {

    private Subsets() {
        // static helpers only
    }

    /**
     * Every subset of {@code items}, 2^n lists in all, elements in input order.
     *
     * <p>{@code go(start)}: first record a copy of the current subset, then for each
     * {@code i} from {@code start} to {@code n - 1}: add {@code items[i]}, call
     * {@code go(i + 1)}, remove it again. Every node of the recursion tree is a subset, so the
     * output is the tree in pre-order: {@code [1, 2, 3]} gives {@code [], [1], [1, 2],
     * [1, 2, 3], [1, 3], [2], [2, 3], [3]}. Equal values are not merged; {@code []} gives
     * {@code [[]]}.
     *
     * <p>O(n * 2^n) time (2^n subsets, each copied in O(n)), O(n) recursion depth.
     *
     * @param items the values (not modified)
     * @return all subsets in backtracking pre-order
     */
    public static List<List<Integer>> subsets(int[] items) {
        List<List<Integer>> out = new ArrayList<>();
        go(items, 0, new ArrayList<>(), out);
        return out;
    }

    private static void go(int[] items, int start, List<Integer> current, List<List<Integer>> out) {
        out.add(new ArrayList<>(current)); // copy: adding `current` itself would alias one list
        for (int i = start; i < items.length; i++) {
            current.add(items[i]);
            go(items, i + 1, current, out);
            current.remove(current.size() - 1);
        }
    }

    /**
     * Demo of subsets by backtracking: the power set of three values in backtracking pre-order,
     * the 2^n growth, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.backtracking.subsets.Subsets}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Subsets ==");
        // Every node of the recursion tree is a subset: record it, then try adding each later item.
        System.out.println("subsets([1, 2, 3]) -> " + subsets(new int[] {1, 2, 3}));
        System.out.println("subsets([1, 2, 3, 4, 5, 6]).size() -> " + subsets(new int[] {1, 2, 3, 4, 5, 6}).size() + " (2^6)");
        // Edge case: the empty set has one subset, itself.
        System.out.println("subsets([]) -> " + subsets(new int[0]));
        try {
            subsets(null);
        } catch (NullPointerException e) {
            System.out.println("subsets(null) -> error: NullPointerException (an array is required)");
        }
    }
}
