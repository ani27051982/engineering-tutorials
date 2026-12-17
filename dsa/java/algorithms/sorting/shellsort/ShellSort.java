package algorithms.sorting.shellsort;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Shell sort: insertion sort over elements {@code gap} apart, for a shrinking sequence of gaps
 * ending at 1.
 *
 * <p>Uses Shell's original gaps {@code n/2, n/4, ..., 1}: O(n^2) worst case with these gaps
 * (better sequences such as Ciura's reach roughly O(n^1.3) in practice), O(1) extra space, not
 * stable. The method returns a <strong>new</strong> list and never modifies its input.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShellSort {

    private ShellSort() {
        // static helpers only
    }

    /**
     * Sorts ascending with Shell sort (gaps {@code n/2, n/4, ..., 1}).
     *
     * <p>Plain insertion sort moves an element one position per comparison, so an element far
     * from home costs O(n) shifts. Large gaps move elements across the list in a few big jumps;
     * each smaller gap starts from an "almost sorted" list. The final gap is 1, a plain insertion
     * sort, which is what guarantees a correct result whatever the earlier gaps did. Long jumps
     * can carry an element past an equal one, so the sort is not stable.
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @param <T>   element type
     * @return a new ascending list
     */
    public static <T extends Comparable<? super T>> List<T> shellSort(List<T> input) {
        List<T> a = new ArrayList<>(input);
        for (int gap = a.size() / 2; gap > 0; gap /= 2) {
            // Gapped insertion sort: every slice a[r], a[r + gap], a[r + 2 gap], ... becomes sorted.
            for (int i = gap; i < a.size(); i++) {
                T current = a.get(i);
                int j = i;
                while (j >= gap && current.compareTo(a.get(j - gap)) < 0) {
                    a.set(j, a.get(j - gap));
                    j -= gap;
                }
                a.set(j, current);
            }
        }
        return a;
    }

    /**
     * Demo of shell sort: sorts a small list and shows that the input is left untouched, then
     * reverse-sorted input, that it also sorts any {@link Comparable} such as strings, an edge
     * case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.sorting.shellsort.ShellSort}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Shell sort ==");
        List<Integer> input = new ArrayList<>(List.of(5, 2, 9, 1, 5, 6));
        System.out.println("shellSort(" + input + ") -> " + shellSort(input));
        System.out.println("input afterwards -> " + input + " (a new list is returned)");
        // Large gaps first move far-away elements quickly; the final gap-1 pass is a plain insertion sort.
        System.out.println("shellSort([9, 8, 7, 6, 5, 4, 3, 2, 1, 0]) -> " + shellSort(List.of(9, 8, 7, 6, 5, 4, 3, 2, 1, 0)));
        System.out.println("shellSort([pear, fig, apple, kiwi]) -> " + shellSort(List.of("pear", "fig", "apple", "kiwi")) + " (any Comparable works)");
        // Edge cases: nothing (or nothing more) to sort.
        System.out.println("shellSort([]) -> " + shellSort(List.<Integer>of()) + ", shellSort([7]) -> " + shellSort(List.of(7)));
        try {
            shellSort(Arrays.asList(3, null, 1));
        } catch (NullPointerException e) {
            System.out.println("shellSort([3, null, 1]) -> error: NullPointerException (null cannot be compared)");
        }
    }
}
