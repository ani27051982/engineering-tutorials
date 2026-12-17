package unit.algorithms.sorting.heapsort;

import algorithms.sorting.heapsort.HeapSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import unit.algorithms.sorting.SortingContract;

/**
 * Unit tests for {@link HeapSort}, using the shared {@link SortingContract}
 * assertions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HeapSortTest {

    @Test
    void sortsEdgeCases() {
        SortingContract.assertHandlesEdgeCases(HeapSort::heapSort);
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        SortingContract.assertMatchesCollectionsSortOnRandomInput(HeapSort::heapSort);
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        SortingContract.assertDoesNotMutateInput(HeapSort::heapSort);
    }

    @Test
    void sortsStrings() {
        SortingContract.assertSortsStrings(HeapSort::heapSort);
    }
}
