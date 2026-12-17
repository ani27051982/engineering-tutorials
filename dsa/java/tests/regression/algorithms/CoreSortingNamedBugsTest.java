package regression.algorithms;

import algorithms.sorting.bubblesort.BubbleSort;
import algorithms.sorting.bucketsort.BucketSort;
import algorithms.sorting.countingsort.CountingSort;
import algorithms.sorting.mergesort.MergeSort;
import algorithms.sorting.radixsort.RadixSort;
import algorithms.sorting.timsort.TimSort;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named tests for sorting bugs that are easy to (re)introduce. Each method name says which bug
 * it guards against; the Javadoc says what the broken version did.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreSortingNamedBugsTest {

    /**
     * A record ordered by key only; the tag shows the input order.
     *
     * @param key the sort key
     * @param tag shows the original order
     */
    record Rec(int key, String tag) implements Comparable<Rec> {
        @Override
        public int compareTo(Rec other) {
            return Integer.compare(key, other.key);
        }
    }

    private static List<String> tags(List<Rec> records) {
        return records.stream().map(Rec::tag).toList();
    }

    /**
     * Bucket index {@code (x - min) * n / (max - min)} sends the maximum to bucket {@code n}, one
     * past the end: IndexOutOfBoundsException whenever the maximum is present.
     */
    @Test
    void bucketSortMaximumLandsInBucketN() {
        assertEquals(List.of(1, 2, 3, 9, 9), BucketSort.bucketSort(List.of(9, 3, 1, 9, 2)));
    }

    /**
     * Taking digits of negative keys directly ({@code -45 % 10 == -5} in Java) gives a negative
     * bucket index; forgetting the shift by the minimum misorders negatives.
     */
    @Test
    void radixSortNegativeNumbers() {
        assertEquals(List.of(-802, -45, -5, 0, 7, 45, 170), RadixSort.radixSort(List.of(170, -45, 7, -802, 0, 45, -5)));
        List<Rec> records = List.of(new Rec(-12, "z"), new Rec(3, "y"), new Rec(-12, "x"), new Rec(-1, "w"));
        assertEquals(List.of("z", "x", "w", "y"), tags(RadixSort.radixSortByKey(records, Rec::key)));
    }

    /**
     * Reversing a non-strictly descending run ({@code a[i] >= a[i+1]}) swaps equal keys and
     * breaks stability.
     */
    @Test
    void timSortReversesNonStrictDescendingRun() {
        List<Rec> records = new ArrayList<>();
        for (int key = 40; key > 0; key--) { // descending pairs with ties, long enough for real runs
            records.add(new Rec(key, key + "b"));
            records.add(new Rec(key, key + "a"));
        }
        List<Rec> sorted = TimSort.timSort(records);
        for (int i = 0; i < sorted.size(); i += 2) {
            assertEquals(sorted.get(i).key() + "b", sorted.get(i).tag(), "equal keys keep input order");
        }
    }

    /**
     * Placing elements left to right at each key's END position reverses equal keys; the
     * right-to-left walk is what makes counting sort stable.
     */
    @Test
    void countingSortForwardPlacementUnstable() {
        List<Rec> records = List.of(new Rec(1, "d"), new Rec(0, "c"), new Rec(1, "b"), new Rec(0, "a"));
        assertEquals(List.of("c", "a", "d", "b"), tags(CountingSort.countingSortByKey(records, Rec::key)));
    }

    /**
     * Without the early exit, bubble sort does n passes even on sorted input: O(n^2) for 200,000
     * elements takes minutes instead of milliseconds.
     */
    @Test
    @Timeout(5)
    void bubbleSortNoEarlyExit() {
        List<Integer> sorted = IntStream.range(0, 200_000).boxed().toList();
        assertEquals(sorted, BubbleSort.bubbleSort(sorted));
    }

    /** A merge that takes from the RIGHT half on ties ({@code <} instead of {@code <=}) is unstable. */
    @Test
    void mergeSortTakesRightOnTie() {
        List<Rec> records = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            records.add(new Rec(i % 2, String.format("%02d", i)));
        }
        List<String> tags = tags(MergeSort.mergeSort(records));
        assertEquals(List.of("00", "02", "04", "06", "08", "10", "12", "14", "16", "18",
                "01", "03", "05", "07", "09", "11", "13", "15", "17", "19"), tags);
    }
}
