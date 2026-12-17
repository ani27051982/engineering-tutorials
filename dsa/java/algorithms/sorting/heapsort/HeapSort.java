package algorithms.sorting.heapsort;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Heap sort: arrange the list as a binary max-heap, then repeatedly move the maximum to the end.
 *
 * <p>O(n log n) in every case, O(1) extra space (ignoring the defensive copy), not stable. The
 * method returns a <strong>new</strong> list and never modifies its input.
 *
 * @author Animesh Kumar Dubey
 */
public final class HeapSort {

    private HeapSort() {
        // static helpers only
    }

    /**
     * Sorts ascending with heap sort: build a max-heap bottom-up in O(n), then swap the root
     * (the maximum) to the end and restore the heap on the shrunken prefix, n - 1 times.
     * O(n log n) in every case, O(1) extra space, not stable.
     *
     * @param input the values to sort (not modified); elements must be non-null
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

    /**
     * Demo of heap sort: sorts a small list and shows that the input is left untouched, then
     * reverse-sorted input, that it also sorts any {@link Comparable} such as strings, an edge
     * case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.sorting.heapsort.HeapSort}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Heap sort ==");
        List<Integer> input = new ArrayList<>(List.of(5, 2, 9, 1, 5, 6));
        System.out.println("heapSort(" + input + ") -> " + heapSort(input));
        System.out.println("input afterwards -> " + input + " (a new list is returned)");
        // Build a max-heap in place, then repeatedly swap the maximum to the end: O(n log n), O(1) extra.
        System.out.println("heapSort([6, 5, 4, 3, 2, 1]) -> " + heapSort(List.of(6, 5, 4, 3, 2, 1)));
        System.out.println("heapSort([pear, fig, apple, kiwi]) -> " + heapSort(List.of("pear", "fig", "apple", "kiwi")) + " (any Comparable works)");
        // Edge cases: nothing (or nothing more) to sort.
        System.out.println("heapSort([]) -> " + heapSort(List.<Integer>of()) + ", heapSort([7]) -> " + heapSort(List.of(7)));
        try {
            heapSort(Arrays.asList(3, null, 1));
        } catch (NullPointerException e) {
            System.out.println("heapSort([3, null, 1]) -> error: NullPointerException (null cannot be compared)");
        }
    }
}
