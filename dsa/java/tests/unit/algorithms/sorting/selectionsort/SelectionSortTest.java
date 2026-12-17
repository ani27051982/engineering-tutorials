package unit.algorithms.sorting.selectionsort;

import algorithms.sorting.selectionsort.SelectionSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import unit.algorithms.sorting.SortingContract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link SelectionSort}, using the shared {@link
 * SortingContract} assertions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SelectionSortTest {

    @Test
    void sortsEdgeCases() {
        SortingContract.assertHandlesEdgeCases(SelectionSort::selectionSort);
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        SortingContract.assertMatchesCollectionsSortOnRandomInput(SelectionSort::selectionSort);
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        SortingContract.assertDoesNotMutateInput(SelectionSort::selectionSort);
    }

    @Test
    void sortsAnyComparable() {
        SortingContract.assertSortsStrings(SelectionSort::selectionSort);
    }

    @Test
    void handlesExtremeIntegerValues() {
        List<Integer> input = List.of(Integer.MAX_VALUE, 0, Integer.MIN_VALUE, -1, Integer.MAX_VALUE);
        assertEquals(List.of(Integer.MIN_VALUE, -1, 0, Integer.MAX_VALUE, Integer.MAX_VALUE), SelectionSort.selectionSort(input));
    }

    @Test
    void sortsReverseSortedInputOfSeveralHundred() {
        List<Integer> sorted = IntStream.range(0, 300).boxed().toList();
        List<Integer> reversed = new ArrayList<>(sorted);
        Collections.reverse(reversed);
        assertEquals(sorted, SelectionSort.selectionSort(reversed));
    }

    @Test
    @DisplayName("selection sort is not stable: the swap jumps 2a over 2b")
    void isNotStable() {
        record Item(int key, String label) implements Comparable<Item> {
            @Override
            public int compareTo(Item other) {
                return Integer.compare(key, other.key);
            }
        }
        List<Item> input = List.of(new Item(2, "a"), new Item(2, "b"), new Item(1, "c"));
        assertEquals(List.of("c", "b", "a"), SelectionSort.selectionSort(input).stream().map(Item::label).toList());
    }
}
