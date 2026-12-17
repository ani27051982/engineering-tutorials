package unit.algorithms.sorting.bubblesort;

import algorithms.sorting.bubblesort.BubbleSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import unit.algorithms.sorting.SortingContract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link BubbleSort}, using the shared {@link SortingContract}
 * assertions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BubbleSortTest {

    @Test
    void sortsEdgeCases() {
        SortingContract.assertHandlesEdgeCases(BubbleSort::bubbleSort);
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        SortingContract.assertMatchesCollectionsSortOnRandomInput(BubbleSort::bubbleSort);
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        SortingContract.assertDoesNotMutateInput(BubbleSort::bubbleSort);
    }

    @Test
    void sortsAnyComparable() {
        SortingContract.assertSortsStrings(BubbleSort::bubbleSort);
    }

    @Test
    @DisplayName("bubbleSort is stable")
    void keepsEqualKeysInOrder() {
        SortingContract.assertStable(BubbleSort::bubbleSort);
    }

    @Test
    void handlesExtremeIntegerValues() {
        List<Integer> input = List.of(Integer.MAX_VALUE, 0, Integer.MIN_VALUE, -1, Integer.MAX_VALUE);
        assertEquals(List.of(Integer.MIN_VALUE, -1, 0, Integer.MAX_VALUE, Integer.MAX_VALUE), BubbleSort.bubbleSort(input));
    }

    @Test
    void sortsReverseSortedInputOfSeveralHundred() {
        List<Integer> sorted = IntStream.range(0, 300).boxed().toList();
        List<Integer> reversed = new ArrayList<>(sorted);
        Collections.reverse(reversed);
        assertEquals(sorted, BubbleSort.bubbleSort(reversed));
    }

    @Test
    @DisplayName("early exit: 200,000 sorted elements take one O(n) pass, not O(n^2)")
    @Timeout(5)
    void sortedInputTakesOnePass() {
        List<Integer> sorted = IntStream.range(0, 200_000).boxed().toList();
        assertEquals(sorted, BubbleSort.bubbleSort(sorted));
    }
}
