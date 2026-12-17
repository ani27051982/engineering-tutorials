package algorithms.sorting.quicksort;

import java.util.ArrayList;
import java.util.List;

/**
 * Quick sort with a median-of-three pivot, three-way partitioning and recursion on the smaller
 * side only.
 *
 * <p>Best O(n) (all equal), average O(n log n), worst O(n^2) time; O(log n) stack depth in every
 * case; not stable. The method returns a <strong>new</strong> list and never modifies its input.
 *
 * @author Animesh Kumar Dubey
 */
public final class QuickSort {

    private QuickSort() {
        // static helpers only
    }

    /**
     * Sorts ascending with quick sort.
     *
     * <p>Two defences against the O(n^2) worst case and stack overflow:
     * <ul>
     *   <li><b>Median of three</b> (first, middle, last) picks a good pivot on already sorted
     *       or reverse-sorted input, where "always take the first element" degrades badly.</li>
     *   <li><b>Three-way partition</b> groups elements equal to the pivot in the middle, so many
     *       duplicates (e.g. all elements equal) cost O(n) instead of O(n^2).</li>
     * </ul>
     * After partitioning we <b>recurse only on the smaller side</b> and loop on the larger one.
     * The recursive call handles at most half the range, so the recursion depth is O(log n)
     * even when pivots are poor.
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @param <T>   element type
     * @return a new ascending list
     */
    public static <T extends Comparable<? super T>> List<T> quickSort(List<T> input) {
        List<T> a = new ArrayList<>(input);
        quickSort(a, 0, a.size() - 1);
        return a;
    }

    /** Sorts the closed range {@code [lo, hi]} of {@code a} in place. */
    private static <T extends Comparable<? super T>> void quickSort(List<T> a, int lo, int hi) {
        while (lo < hi) {
            T pivot = medianOfThree(a.get(lo), a.get(lo + (hi - lo) / 2), a.get(hi));
            // Dutch national flag partition. Invariant while i <= gt:
            //   a[lo..lt-1] < pivot, a[lt..i-1] == pivot, a[gt+1..hi] > pivot, a[i..gt] unseen.
            int lt = lo;
            int i = lo;
            int gt = hi;
            while (i <= gt) {
                int cmp = a.get(i).compareTo(pivot);
                if (cmp < 0) {
                    swap(a, lt++, i++);
                } else if (cmp > 0) {
                    swap(a, i, gt--); // do not advance i: the swapped-in element is unseen
                } else {
                    i++;
                }
            }
            // Recurse on the smaller part, iterate on the larger one.
            if (lt - lo < hi - gt) {
                quickSort(a, lo, lt - 1);
                lo = gt + 1;
            } else {
                quickSort(a, gt + 1, hi);
                hi = lt - 1;
            }
        }
    }

    /** Returns the median of three values (the one that is neither the smallest nor the largest). */
    private static <T extends Comparable<? super T>> T medianOfThree(T x, T y, T z) {
        if (x.compareTo(y) > 0) {
            T t = x;
            x = y;
            y = t;
        }
        // now x <= y
        if (y.compareTo(z) <= 0) {
            return y;
        }
        // z < y, so the median is the larger of x and z
        return x.compareTo(z) >= 0 ? x : z;
    }

    private static <T> void swap(List<T> a, int i, int j) {
        T t = a.get(i);
        a.set(i, a.get(j));
        a.set(j, t);
    }
}
