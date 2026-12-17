package algorithms.sorting.bubblesort;

import java.util.ArrayList;
import java.util.Arrays;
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

    /**
     * Demo of bubble sort: sorts a small list and shows that the input is left untouched, then
     * that already sorted input finishes after one clean pass, that equal keys keep their order
     * (stable), an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.sorting.bubblesort.BubbleSort}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Bubble sort ==");
        List<Integer> input = new ArrayList<>(List.of(5, 2, 9, 1, 5, 6));
        System.out.println("bubbleSort(" + input + ") -> " + bubbleSort(input));
        System.out.println("input afterwards -> " + input + " (a new list is returned)");
        // Already sorted: the first pass makes no swap, so the loop stops early (O(n) best case).
        System.out.println("bubbleSort([1, 2, 3, 4]) -> " + bubbleSort(List.of(1, 2, 3, 4)) + " (one pass, no swaps)");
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
        System.out.println("bubbleSort(" + cards + ") -> " + bubbleSort(cards));
        // Edge cases: nothing (or nothing more) to sort.
        System.out.println("bubbleSort([]) -> " + bubbleSort(List.<Integer>of()) + ", bubbleSort([7]) -> " + bubbleSort(List.of(7)));
        try {
            bubbleSort(Arrays.asList(3, null, 1));
        } catch (NullPointerException e) {
            System.out.println("bubbleSort([3, null, 1]) -> error: NullPointerException (null cannot be compared)");
        }
    }
}
