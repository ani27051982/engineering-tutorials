package integration;

import algorithms.searching.binarysearch.BinarySearch;
import algorithms.sorting.heapsort.HeapSort;
import algorithms.sorting.insertionsort.InsertionSort;
import algorithms.sorting.mergesort.MergeSort;
import algorithms.sorting.quicksort.QuickSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sorting + searching: the output of every sort is a valid input for binary search and lower
 * bound, which only work on ascending data.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsSortingSearchingTest {

    private static final Map<String, UnaryOperator<List<Integer>>> SORTS = Map.of(
            "insertionSort", InsertionSort::insertionSort,
            "mergeSort", MergeSort::mergeSort,
            "quickSort", QuickSort::quickSort,
            "heapSort", HeapSort::heapSort);

    @Test
    @DisplayName("every element of every sort's output is found by binarySearch and lowerBound")
    void everySortedOutputIsSearchable() {
        Random random = new Random(7);
        for (int trial = 0; trial < 20; trial++) {
            List<Integer> data = new ArrayList<>();
            int n = 1 + random.nextInt(80);
            for (int i = 0; i < n; i++) {
                data.add(random.nextInt(41) - 20);
            }
            for (Map.Entry<String, UnaryOperator<List<Integer>>> sort : SORTS.entrySet()) {
                List<Integer> sorted = sort.getValue().apply(data);
                for (int value : sorted) {
                    int first = BinarySearch.binarySearch(sorted, value);
                    assertEquals(BinarySearch.lowerBound(sorted, value), first, sort.getKey());
                    assertEquals(sorted.indexOf(value), first, sort.getKey() + ": leftmost index of " + value);
                }
                // Values that are absent: lowerBound is still a valid insertion point.
                for (int probe = -25; probe <= 25; probe++) {
                    int at = BinarySearch.lowerBound(sorted, probe);
                    assertTrue(at == sorted.size() || sorted.get(at) >= probe);
                    assertTrue(at == 0 || sorted.get(at - 1) < probe);
                }
            }
        }
    }
}
