package algorithms.sorting;

import java.util.ArrayList;
import java.util.List;

/**
 * Four classic comparison sorts.
 *
 * <p>Every method returns a <strong>new</strong> sorted list and never modifies its input, so
 * callers can compare algorithms on the same data. Elements must be non-null and mutually
 * comparable; ordering is ascending by {@link Comparable#compareTo}.
 *
 * <table>
 *   <caption>Complexity summary</caption>
 *   <tr><th>Algorithm</th><th>Best</th><th>Average</th><th>Worst</th><th>Extra space</th><th>Stable</th></tr>
 *   <tr><td>insertion</td><td>O(n)</td><td>O(n^2)</td><td>O(n^2)</td><td>O(1)</td><td>yes</td></tr>
 *   <tr><td>merge</td><td>O(n log n)</td><td>O(n log n)</td><td>O(n log n)</td><td>O(n)</td><td>yes</td></tr>
 *   <tr><td>quick</td><td>O(n)</td><td>O(n log n)</td><td>O(n^2)</td><td>O(log n)</td><td>no</td></tr>
 *   <tr><td>heap</td><td>O(n log n)</td><td>O(n log n)</td><td>O(n log n)</td><td>O(1)</td><td>no</td></tr>
 * </table>
 * (The "extra space" column ignores the copy each method makes to avoid mutating the input.)
 */
public final class Sorting {

    private Sorting() {
        // static helpers only
    }

    /**
     * Insertion sort: grow a sorted prefix one element at a time, shifting larger elements
     * right to open a gap. O(n^2) worst case, O(n) on already sorted input; stable. The best
     * choice for tiny or nearly sorted inputs, which is why library sorts use it for small
     * ranges.
     *
     * @param input the values to sort (not modified)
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

    /**
     * Merge sort (top-down): split in half, sort each half, merge the two sorted halves.
     * O(n log n) in every case and stable; needs an O(n) buffer.
     *
     * @param input the values to sort (not modified)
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

    /**
     * Quick sort with a median-of-three pivot and three-way partitioning.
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
     * @param input the values to sort (not modified)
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

    /**
     * Heap sort: arrange the array as a binary max-heap, then repeatedly swap the maximum (the
     * root) to the end and restore the heap on the shrunken prefix. O(n log n) in every case,
     * O(1) extra space, not stable.
     *
     * @param input the values to sort (not modified)
     * @param <T>   element type
     * @return a new ascending list
     */
    public static <T extends Comparable<? super T>> List<T> heapSort(List<T> input) {
        List<T> a = new ArrayList<>(input);
        int n = a.size();
        // Build the heap bottom-up: leaves (indices >= n/2) are already one-element heaps.
        // This loop is O(n) overall, not O(n log n), because most nodes are near the bottom.
        for (int i = n / 2 - 1; i >= 0; i--) {
            siftDown(a, i, n);
        }
        for (int end = n - 1; end > 0; end--) {
            swap(a, 0, end); // the maximum goes to its final position
            siftDown(a, 0, end);
        }
        return a;
    }

    /** Restores the max-heap property for the subtree at {@code i} within {@code a[0..size-1]}. */
    private static <T extends Comparable<? super T>> void siftDown(List<T> a, int i, int size) {
        while (true) {
            int largest = i;
            int left = 2 * i + 1;
            int right = left + 1;
            if (left < size && a.get(left).compareTo(a.get(largest)) > 0) {
                largest = left;
            }
            if (right < size && a.get(right).compareTo(a.get(largest)) > 0) {
                largest = right;
            }
            if (largest == i) {
                return;
            }
            swap(a, i, largest);
            i = largest;
        }
    }

    private static <T> void swap(List<T> a, int i, int j) {
        T t = a.get(i);
        a.set(i, a.get(j));
        a.set(j, t);
    }
}
