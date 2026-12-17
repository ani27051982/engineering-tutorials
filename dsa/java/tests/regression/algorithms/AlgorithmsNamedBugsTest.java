package regression.algorithms;

import algorithms.dynamicprogramming.fibonacci.Fibonacci;
import algorithms.searching.binarysearch.BinarySearch;
import algorithms.sorting.heapsort.HeapSort;
import algorithms.sorting.insertionsort.InsertionSort;
import algorithms.sorting.mergesort.MergeSort;
import algorithms.sorting.quicksort.QuickSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named tests for algorithm bugs that are easy to reintroduce. Each method name says which bug
 * it guards against; the Javadoc says what the broken version did. New lessons put their own
 * named-bug tests in their own file next to this one.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class AlgorithmsNamedBugsTest {

    /**
     * A first-element pivot with recursion on both sides recurses n deep on sorted input and
     * throws StackOverflowError (and takes O(n^2) time). Median-of-three plus "recurse on the
     * smaller side" keeps it fast and shallow.
     */
    @Test
    @Timeout(10)
    @DisplayName("quick sort on 100,000 sorted, reversed and equal elements does not overflow the stack")
    void quickSortOnLargeSortedInputDoesNotOverflowStack() {
        List<Integer> sorted = IntStream.range(0, 100_000).boxed().toList();
        List<Integer> reversed = new ArrayList<>(sorted);
        Collections.reverse(reversed);
        List<Integer> equal = Collections.nCopies(100_000, 7);
        assertEquals(sorted, QuickSort.quickSort(sorted));
        assertEquals(sorted, QuickSort.quickSort(reversed));
        assertEquals(equal, QuickSort.quickSort(equal));
        assertEquals(sorted.subList(0, 10_000), QuickSort.quickSort(sorted.subList(0, 10_000)));
    }

    /**
     * A sort that works in place on the caller's list silently reorders the caller's data.
     */
    @Test
    void sortsReturnNewListsAndNeverMutateInput() {
        List<Integer> input = new ArrayList<>(List.of(3, 1, 2));
        InsertionSort.insertionSort(input);
        MergeSort.mergeSort(input);
        QuickSort.quickSort(input);
        HeapSort.heapSort(input);
        assertEquals(List.of(3, 1, 2), input);
    }

    /**
     * Computing Fibonacci with doubles loses precision above 2^53; F(70) and beyond must be
     * exact.
     */
    @Test
    void fibonacciSeventyIsExact() {
        assertEquals(190_392_490_709_135L, Fibonacci.fibonacciBottomUp(70));
        assertEquals(190_392_490_709_135L, Fibonacci.fibonacciMemo(70));
    }

    /**
     * A binary search that returns the first match it hits (not the leftmost) gives an
     * arbitrary index among duplicates.
     */
    @Test
    void binarySearchReturnsLeftmostAmongManyDuplicates() {
        List<Integer> data = new ArrayList<>(Collections.nCopies(1_000, 5));
        data.add(0, 1);
        assertEquals(1, BinarySearch.binarySearch(data, 5));
    }
}
