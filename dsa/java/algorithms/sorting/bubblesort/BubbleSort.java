package algorithms.sorting.bubblesort;

import java.util.ArrayList;
import java.util.List;

/**
 * Bubble sort: sweep over the list swapping adjacent out-of-order pairs, so the largest
 * remaining element "bubbles" to the end of each pass.
 *
 * <p>Best O(n) (already sorted, thanks to the early exit), average and worst O(n^2) time, O(1)
 * extra space, stable. The method returns a <strong>new</strong> list and never modifies its
 * input.
 *
 * @author Animesh Kumar Dubey
 */
public final class BubbleSort {

    private BubbleSort() {
        // static helpers only
    }

    /**
     * Sorts ascending with bubble sort.
     *
     * <p>Invariant: after pass {@code p}, the last {@code p} positions hold the {@code p} largest
     * elements in their final order, so each pass can stop one position earlier. A pass that
     * makes no swap proves the list is sorted, and we stop: that early exit is what makes the
     * best case O(n) (one pass over sorted input). Swapping only when {@code a[i+1] < a[i]}
     * (strictly) never moves equal elements past each other, so the sort is stable.
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @param <T>   element type
     * @return a new ascending list
     */
    public static <T extends Comparable<? super T>> List<T> bubbleSort(List<T> input) {
        List<T> a = new ArrayList<>(input);
        for (int end = a.size() - 1; end > 0; end--) {
            boolean swapped = false;
            for (int i = 0; i < end; i++) {
                if (a.get(i + 1).compareTo(a.get(i)) < 0) {
                    T tmp = a.get(i);
                    a.set(i, a.get(i + 1));
                    a.set(i + 1, tmp);
                    swapped = true;
                }
            }
            if (!swapped) {
                break; // no swap in a whole pass: already sorted
            }
        }
        return a;
    }
}
