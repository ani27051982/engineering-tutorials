package algorithms.sorting.mergesort;

import java.util.ArrayList;
import java.util.List;

/**
 * Merge sort (top-down): split in half, sort each half, merge the two sorted halves.
 *
 * <p>O(n log n) in every case, O(n) extra space for the merge buffer, stable. The method
 * returns a <strong>new</strong> list and never modifies its input.
 *
 * @author Animesh Kumar Dubey
 */
public final class MergeSort {

    private MergeSort() {
        // static helpers only
    }

    /**
     * Sorts ascending with top-down merge sort. O(n log n) time in every case, O(n) buffer,
     * stable.
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @param <T>   element type
     * @return a new ascending list
     */
    public static <T extends Comparable<? super T>> List<T> mergeSort(List<T> input) {
        List<T> a = new ArrayList<>(input);
        List<T> buffer = new ArrayList<>(input);
        mergeSort(a, buffer, 0, a.size());
        return a;
    }

    /** Sorts the half-open range {@code [lo, hi)} of {@code a}, using {@code buffer} as scratch. */
    private static <T extends Comparable<? super T>> void mergeSort(List<T> a, List<T> buffer, int lo, int hi) {
        if (hi - lo < 2) {
            return; // 0 or 1 element is already sorted
        }
        int mid = lo + (hi - lo) / 2;
        mergeSort(a, buffer, lo, mid);
        mergeSort(a, buffer, mid, hi);
        for (int k = lo; k < hi; k++) {
            buffer.set(k, a.get(k));
        }
        int i = lo;
        int j = mid;
        for (int k = lo; k < hi; k++) {
            // "<=" takes from the left half on ties, which is what makes merge sort stable.
            if (j >= hi || (i < mid && buffer.get(i).compareTo(buffer.get(j)) <= 0)) {
                a.set(k, buffer.get(i++));
            } else {
                a.set(k, buffer.get(j++));
            }
        }
    }
}
