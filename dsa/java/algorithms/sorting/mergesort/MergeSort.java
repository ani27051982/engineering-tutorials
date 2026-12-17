package algorithms.sorting.mergesort;

import java.util.ArrayList;
import java.util.Arrays;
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

    /**
     * Demo of merge sort: sorts a small list and shows that the input is left untouched, then
     * reverse-sorted input, that equal keys keep their order (stable), an edge case and a caught
     * error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.sorting.mergesort.MergeSort}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Merge sort ==");
        List<Integer> input = new ArrayList<>(List.of(5, 2, 9, 1, 5, 6));
        System.out.println("mergeSort(" + input + ") -> " + mergeSort(input));
        System.out.println("input afterwards -> " + input + " (a new list is returned)");
        // Always O(n log n): the split does not depend on the values, so reverse order is no worse.
        System.out.println("mergeSort([6, 5, 4, 3, 2, 1]) -> " + mergeSort(List.of(6, 5, 4, 3, 2, 1)));
        // Stability: a Card compares by rank only, so the two 5s are "equal" and must keep their
        // input order (hearts before spades). Sorting by a second key relies on this.
        record Card(int rank, String suit) implements Comparable<Card> {
            @Override
            public int compareTo(Card other) {
                return Integer.compare(rank, other.rank);
            }

            @Override
            public String toString() {
                return rank + " " + suit;
            }
        }
        List<Card> cards = List.of(new Card(5, "hearts"), new Card(2, "clubs"), new Card(5, "spades"), new Card(1, "diamonds"));
        System.out.println("mergeSort(" + cards + ") -> " + mergeSort(cards));
        // Edge cases: nothing (or nothing more) to sort.
        System.out.println("mergeSort([]) -> " + mergeSort(List.<Integer>of()) + ", mergeSort([7]) -> " + mergeSort(List.of(7)));
        try {
            mergeSort(Arrays.asList(3, null, 1));
        } catch (NullPointerException e) {
            System.out.println("mergeSort([3, null, 1]) -> error: NullPointerException (null cannot be compared)");
        }
    }
}
