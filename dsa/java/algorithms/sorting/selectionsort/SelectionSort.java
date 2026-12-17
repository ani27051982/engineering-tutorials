package algorithms.sorting.selectionsort;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Selection sort: repeatedly select the minimum of the unsorted suffix and swap it to the front
 * of that suffix.
 *
 * <p>O(n^2) comparisons in every case, but at most n - 1 swaps, O(1) extra space, not stable.
 * The method returns a <strong>new</strong> list and never modifies its input.
 *
 * @author Animesh Kumar Dubey
 */
public final class SelectionSort {

    private SelectionSort() {
        // static helpers only
    }

    /**
     * Sorts ascending with selection sort.
     *
     * <p>Invariant: {@code a[0..i-1]} holds the {@code i} smallest elements in order. The
     * minimum is the <em>first</em> occurrence on ties ({@code <}, not {@code <=}), but the swap
     * that moves it can still jump an element over its equals, which is why selection sort is
     * not stable (e.g. {@code [2a, 2b, 1]}: swapping 1 with {@code 2a} gives {@code [1, 2b, 2a]}).
     * Its one strength is the small number of writes: useful when writing is much more expensive
     * than reading.
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @param <T>   element type
     * @return a new ascending list
     */
    public static <T extends Comparable<? super T>> List<T> selectionSort(List<T> input) {
        List<T> a = new ArrayList<>(input);
        for (int i = 0; i < a.size() - 1; i++) {
            int min = i;
            for (int j = i + 1; j < a.size(); j++) {
                if (a.get(j).compareTo(a.get(min)) < 0) {
                    min = j;
                }
            }
            if (min != i) {
                T tmp = a.get(i);
                a.set(i, a.get(min));
                a.set(min, tmp);
            }
        }
        return a;
    }

    /**
     * Demo of selection sort: sorts a small list and shows that the input is left untouched, then
     * that sorted input costs just as much, that it also sorts any {@link Comparable} such as
     * strings, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.sorting.selectionsort.SelectionSort}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Selection sort ==");
        List<Integer> input = new ArrayList<>(List.of(5, 2, 9, 1, 5, 6));
        System.out.println("selectionSort(" + input + ") -> " + selectionSort(input));
        System.out.println("input afterwards -> " + input + " (a new list is returned)");
        // Every pass scans the whole unsorted suffix for its minimum, sorted input or not: always O(n^2).
        System.out.println("selectionSort([1, 2, 3, 4]) -> " + selectionSort(List.of(1, 2, 3, 4)) + " (still n^2/2 comparisons)");
        System.out.println("selectionSort([pear, fig, apple, kiwi]) -> " + selectionSort(List.of("pear", "fig", "apple", "kiwi")) + " (any Comparable works)");
        // Edge cases: nothing (or nothing more) to sort.
        System.out.println("selectionSort([]) -> " + selectionSort(List.<Integer>of()) + ", selectionSort([7]) -> " + selectionSort(List.of(7)));
        try {
            selectionSort(Arrays.asList(3, null, 1));
        } catch (NullPointerException e) {
            System.out.println("selectionSort([3, null, 1]) -> error: NullPointerException (null cannot be compared)");
        }
    }
}
