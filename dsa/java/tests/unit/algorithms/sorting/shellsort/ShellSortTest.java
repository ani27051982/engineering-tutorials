package unit.algorithms.sorting.shellsort;

import algorithms.sorting.shellsort.ShellSort;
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
 * Unit tests for {@link ShellSort}, using the shared {@link SortingContract}
 * assertions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ShellSortTest {

    @Test
    void sortsEdgeCases() {
        SortingContract.assertHandlesEdgeCases(ShellSort::shellSort);
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        SortingContract.assertMatchesCollectionsSortOnRandomInput(ShellSort::shellSort);
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        SortingContract.assertDoesNotMutateInput(ShellSort::shellSort);
    }

    @Test
    void sortsAnyComparable() {
        SortingContract.assertSortsStrings(ShellSort::shellSort);
    }

    @Test
    void handlesExtremeIntegerValues() {
        List<Integer> input = List.of(Integer.MAX_VALUE, 0, Integer.MIN_VALUE, -1, Integer.MAX_VALUE);
        assertEquals(List.of(Integer.MIN_VALUE, -1, 0, Integer.MAX_VALUE, Integer.MAX_VALUE), ShellSort.shellSort(input));
    }

    @Test
    void sortsReverseSortedInputOfSeveralHundred() {
        List<Integer> sorted = IntStream.range(0, 300).boxed().toList();
        List<Integer> reversed = new ArrayList<>(sorted);
        Collections.reverse(reversed);
        assertEquals(sorted, ShellSort.shellSort(reversed));
    }

    @Test
    void sortsAllLengthsUpToSixtyFour() {
        Random random = new Random(11);
        for (int n = 0; n <= 64; n++) {
            List<Integer> input = random.ints(n, -50, 50).boxed().toList();
            List<Integer> expected = new ArrayList<>(input);
            Collections.sort(expected);
            assertEquals(expected, ShellSort.shellSort(input), "n = " + n);
        }
    }
}
