package algorithms.backtracking.permutations;

import java.util.ArrayList;
import java.util.List;

/**
 * All permutations of a list by backtracking with a {@code used[]} array. O(n * n!) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class Permutations {

    private Permutations() {
        // static helpers only
    }

    /**
     * Every arrangement of {@code items}, n! lists in all.
     *
     * <p>At each depth, try every position not used yet, in increasing index order: mark it,
     * append its value, recurse, then remove the value and unmark it. The output is therefore
     * in lexicographic order of the INDEX sequences: {@code [3, 1, 2]} starts
     * {@code [3, 1, 2], [3, 2, 1], [1, 3, 2]}. Equal values are not merged ({@code [1, 1, 2]}
     * gives 6 lists), and the empty list has one permutation, {@code []}.
     *
     * <p>O(n * n!) time (n! leaves, each copied in O(n)), O(n) extra space besides the output.
     * The swap-based algorithm is also O(n * n!) but emits a different order.
     *
     * @param items the values (not modified)
     * @return all permutations
     */
    public static List<List<Integer>> permutations(int[] items) {
        List<List<Integer>> out = new ArrayList<>();
        generate(items, new boolean[items.length], new ArrayList<>(), out);
        return out;
    }

    private static void generate(int[] items, boolean[] used, List<Integer> current, List<List<Integer>> out) {
        if (current.size() == items.length) {
            out.add(new ArrayList<>(current)); // a copy: current keeps changing
            return;
        }
        for (int i = 0; i < items.length; i++) {
            if (used[i]) {
                continue;
            }
            used[i] = true;
            current.add(items[i]);
            generate(items, used, current, out);
            current.remove(current.size() - 1);
            used[i] = false;
        }
    }
}
