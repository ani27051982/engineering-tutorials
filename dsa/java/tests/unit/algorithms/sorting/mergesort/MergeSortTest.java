package unit.algorithms.sorting.mergesort;

import algorithms.sorting.mergesort.MergeSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import unit.algorithms.sorting.SortingContract;

/**
 * Unit tests for {@link MergeSort}, using the shared {@link SortingContract}
 * assertions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MergeSortTest {

    @Test
    void sortsEdgeCases() {
        SortingContract.assertHandlesEdgeCases(MergeSort::mergeSort);
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        SortingContract.assertMatchesCollectionsSortOnRandomInput(MergeSort::mergeSort);
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        SortingContract.assertDoesNotMutateInput(MergeSort::mergeSort);
    }

    @Test
    @DisplayName("merge sort is stable")
    void keepsEqualKeysInOrder() {
        SortingContract.assertStable(MergeSort::mergeSort);
    }
}
