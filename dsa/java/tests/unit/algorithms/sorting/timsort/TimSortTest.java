package unit.algorithms.sorting.timsort;

import algorithms.sorting.timsort.TimSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import unit.algorithms.sorting.SortingContract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link TimSort}, using the shared {@link SortingContract}
 * assertions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TimSortTest {

    @Test
    void sortsEdgeCases() {
        SortingContract.assertHandlesEdgeCases(TimSort::timSort);
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        SortingContract.assertMatchesCollectionsSortOnRandomInput(TimSort::timSort);
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        SortingContract.assertDoesNotMutateInput(TimSort::timSort);
    }

    @Test
    void sortsAnyComparable() {
        SortingContract.assertSortsStrings(TimSort::timSort);
    }

    @Test
    @DisplayName("timSort is stable")
    void keepsEqualKeysInOrder() {
        SortingContract.assertStable(TimSort::timSort);
    }

    @Test
    void handlesExtremeIntegerValues() {
        List<Integer> input = List.of(Integer.MAX_VALUE, 0, Integer.MIN_VALUE, -1, Integer.MAX_VALUE);
        assertEquals(List.of(Integer.MIN_VALUE, -1, 0, Integer.MAX_VALUE, Integer.MAX_VALUE), TimSort.timSort(input));
    }

    @Test
    void sortsReverseSortedInputOfSeveralHundred() {
        List<Integer> sorted = IntStream.range(0, 300).boxed().toList();
        List<Integer> reversed = new ArrayList<>(sorted);
        Collections.reverse(reversed);
        assertEquals(sorted, TimSort.timSort(reversed));
    }

    /** Records compare by key only; the label shows the original order. */
    private record Keyed(int key, String label) implements Comparable<Keyed> {
        @Override
        public int compareTo(Keyed other) {
            return Integer.compare(key, other.key);
        }
    }

    @Test
    @DisplayName("long inputs exercise natural runs, MIN_RUN extension and merging")
    void matchesCollectionsSortOnLongInputs() {
        Random random = new Random(5);
        for (int n : new int[] {31, 32, 33, 63, 64, 65, 100, 257, 1000, 5000}) {
            List<Integer> input = random.ints(n, -100, 100).boxed().toList();
            List<Integer> expected = new ArrayList<>(input);
            Collections.sort(expected);
            assertEquals(expected, TimSort.timSort(input), "n = " + n);
        }
    }

    @Test
    @DisplayName("stable on 2,000 records with few distinct keys and descending runs")
    void stableOnLongInputWithManyTies() {
        Random random = new Random(9);
        List<Keyed> input = new ArrayList<>();
        for (int i = 0; i < 2_000; i++) {
            int key = i % 200 < 100 ? 9 - (i % 100) / 10 : random.nextInt(10); // descending blocks with ties
            input.add(new Keyed(key, String.format("%04d", i)));
        }
        List<Keyed> expected = new ArrayList<>(input);
        expected.sort(null); // List.sort is stable
        assertEquals(expected, TimSort.timSort(input));
    }

    @Test
    @DisplayName("a non-strict descending run is not reversed (equal keys would swap)")
    void nonStrictDescendingRunKeepsTiesInOrder() {
        List<Keyed> input = List.of(new Keyed(3, "a"), new Keyed(2, "b"), new Keyed(2, "c"), new Keyed(1, "d"));
        assertEquals(List.of("d", "b", "c", "a"), TimSort.timSort(input).stream().map(Keyed::label).toList());
    }
}
