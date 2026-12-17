package algorithms.sorting.insertionsort;

import java.util.ArrayList;
import java.util.List;

/**
 * Insertion sort: grow a sorted prefix one element at a time.
 *
 * <p>Best O(n) (already sorted input), average and worst O(n^2), O(1) extra space, stable.
 * The method returns a <strong>new</strong> list and never modifies its input.
 *
 * @author Animesh Kumar Dubey
 */
public final class InsertionSort {

    private InsertionSort() {
        // static helpers only
    }

    /**
     * Sorts ascending by shifting larger elements right to open a gap for each new element.
     * The best choice for tiny or nearly sorted inputs, which is why library sorts use it for
     * small ranges. O(n^2) worst case, O(n) on sorted input; stable.
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @param <T>   element type
     * @return a new ascending list
     */
    public static <T extends Comparable<? super T>> List<T> insertionSort(List<T> input) {
        List<T> a = new ArrayList<>(input);
        for (int i = 1; i < a.size(); i++) {
            T current = a.get(i);
            int j = i - 1;
            // Invariant: a[0..i-1] is sorted. Strict ">" keeps equal elements in order (stable).
            while (j >= 0 && a.get(j).compareTo(current) > 0) {
                a.set(j + 1, a.get(j));
                j--;
            }
            a.set(j + 1, current);
        }
        return a;
    }
}
