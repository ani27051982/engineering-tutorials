package unit.algorithms.sorting.insertionsort;

import algorithms.sorting.insertionsort.InsertionSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import unit.algorithms.sorting.SortingContract;

/**
 * Unit tests for {@link InsertionSort}, using the shared {@link
 * SortingContract} assertions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InsertionSortTest {

    @Test
    void sortsEdgeCases() {
        SortingContract.assertHandlesEdgeCases(InsertionSort::insertionSort);
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        SortingContract.assertMatchesCollectionsSortOnRandomInput(InsertionSort::insertionSort);
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        SortingContract.assertDoesNotMutateInput(InsertionSort::insertionSort);
    }

    @Test
    @DisplayName("insertion sort is stable")
    void keepsEqualKeysInOrder() {
        SortingContract.assertStable(InsertionSort::insertionSort);
    }
}
