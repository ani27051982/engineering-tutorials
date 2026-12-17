package unit.algorithms.sorting.quicksort;

import algorithms.sorting.quicksort.QuickSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import unit.algorithms.sorting.SortingContract;

/**
 * Unit tests for {@link QuickSort}, using the shared {@link SortingContract}
 * assertions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class QuickSortTest {

    @Test
    void sortsEdgeCases() {
        SortingContract.assertHandlesEdgeCases(QuickSort::quickSort);
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        SortingContract.assertMatchesCollectionsSortOnRandomInput(QuickSort::quickSort);
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        SortingContract.assertDoesNotMutateInput(QuickSort::quickSort);
    }

    @Test
    void sortsStrings() {
        SortingContract.assertSortsStrings(QuickSort::quickSort);
    }
}
