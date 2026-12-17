package regression.algorithms;

import algorithms.sorting.heapsort.HeapSort;
import algorithms.sorting.insertionsort.InsertionSort;
import algorithms.sorting.mergesort.MergeSort;
import algorithms.sorting.quicksort.QuickSort;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Replays {@code algorithms/sorting.json} against every sort that existed before the expansion.
 * A new sorting lesson adds its own fixture test calling {@link Fixtures#sortingTests} instead
 * of editing this table.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class SortingFixturesTest {

    /** The sorts under test, in report order. */
    private static Map<String, UnaryOperator<List<Integer>>> sorts() {
        Map<String, UnaryOperator<List<Integer>>> sorts = new LinkedHashMap<>();
        sorts.put("insertionSort", InsertionSort::insertionSort);
        sorts.put("mergeSort", MergeSort::mergeSort);
        sorts.put("quickSort", QuickSort::quickSort);
        sorts.put("heapSort", HeapSort::heapSort);
        return sorts;
    }

    @TestFactory
    Stream<DynamicNode> sortingCasesForEverySort() {
        return sorts().entrySet().stream().map(sort -> DynamicContainer.dynamicContainer(sort.getKey(),
                Fixtures.sortingTests(sort.getKey(), sort.getValue())));
    }
}
