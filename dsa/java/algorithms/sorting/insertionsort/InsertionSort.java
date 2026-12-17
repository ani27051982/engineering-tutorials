package algorithms.sorting.insertionsort;

import java.util.ArrayList;
import java.util.Arrays;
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

    /**
     * Demo of insertion sort: sorts a small list and shows that the input is left untouched, then
     * nearly sorted input, that equal keys keep their order (stable), an edge case and a caught
     * error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.sorting.insertionsort.InsertionSort}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Insertion sort ==");
        List<Integer> input = new ArrayList<>(List.of(5, 2, 9, 1, 5, 6));
        System.out.println("insertionSort(" + input + ") -> " + insertionSort(input));
        System.out.println("input afterwards -> " + input + " (a new list is returned)");
        // Nearly sorted input is the best case: each element moves only a step or two.
        System.out.println("insertionSort([1, 2, 4, 3, 5, 6]) -> " + insertionSort(List.of(1, 2, 4, 3, 5, 6)) + " (one shift)");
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
        System.out.println("insertionSort(" + cards + ") -> " + insertionSort(cards));
        // Edge cases: nothing (or nothing more) to sort.
        System.out.println("insertionSort([]) -> " + insertionSort(List.<Integer>of()) + ", insertionSort([7]) -> " + insertionSort(List.of(7)));
        try {
            insertionSort(Arrays.asList(3, null, 1));
        } catch (NullPointerException e) {
            System.out.println("insertionSort([3, null, 1]) -> error: NullPointerException (null cannot be compared)");
        }
    }
}
