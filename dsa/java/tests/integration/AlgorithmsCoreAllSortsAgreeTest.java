package integration;

import algorithms.sorting.bubblesort.BubbleSort;
import algorithms.sorting.bucketsort.BucketSort;
import algorithms.sorting.countingsort.CountingSort;
import algorithms.sorting.heapsort.HeapSort;
import algorithms.sorting.insertionsort.InsertionSort;
import algorithms.sorting.mergesort.MergeSort;
import algorithms.sorting.quicksort.QuickSort;
import algorithms.sorting.radixsort.RadixSort;
import algorithms.sorting.selectionsort.SelectionSort;
import algorithms.sorting.shellsort.ShellSort;
import algorithms.sorting.timsort.TimSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * All eleven sorting lessons side by side: on the same seeded random inputs they must produce
 * the same list as {@code List.sort}, and the six stable ones must produce the same record order.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsCoreAllSortsAgreeTest {

    /**
     * A record ordered by key only.
     *
     * @param key   sort key
     * @param index position in the input
     */
    record Rec(int key, int index) implements Comparable<Rec> {
        @Override
        public int compareTo(Rec other) {
            return Integer.compare(key, other.key);
        }
    }

    private static Map<String, UnaryOperator<List<Integer>>> sorts() {
        Map<String, UnaryOperator<List<Integer>>> sorts = new LinkedHashMap<>();
        sorts.put("bubbleSort", BubbleSort::bubbleSort);
        sorts.put("selectionSort", SelectionSort::selectionSort);
        sorts.put("insertionSort", InsertionSort::insertionSort);
        sorts.put("mergeSort", MergeSort::mergeSort);
        sorts.put("quickSort", QuickSort::quickSort);
        sorts.put("heapSort", HeapSort::heapSort);
        sorts.put("countingSort", CountingSort::countingSort);
        sorts.put("radixSort", RadixSort::radixSort);
        sorts.put("bucketSort", BucketSort::bucketSort);
        sorts.put("shellSort", ShellSort::shellSort);
        sorts.put("timSort", TimSort::timSort);
        return sorts;
    }

    @Test
    @DisplayName("all 11 sorts agree with List.sort on 200 seeded random inputs")
    void allSortsAgree() {
        Random random = new Random(2026);
        Map<String, UnaryOperator<List<Integer>>> sorts = sorts();
        for (int trial = 0; trial < 200; trial++) {
            int n = random.nextInt(trial % 10 == 0 ? 400 : 60);
            int spread = 1 + random.nextInt(trial % 3 == 0 ? 5 : 10_000); // sometimes many duplicates
            List<Integer> input = random.ints(n, -spread, spread + 1).boxed().toList();
            List<Integer> expected = new ArrayList<>(input);
            expected.sort(null);
            for (Map.Entry<String, UnaryOperator<List<Integer>>> sort : sorts.entrySet()) {
                assertEquals(expected, sort.getValue().apply(input), sort.getKey() + " on trial " + trial);
            }
        }
    }

    @Test
    @DisplayName("the six stable sorts give the same order on records with equal keys")
    void stableSortsAgreeOnRecords() {
        Random random = new Random(77);
        Map<String, UnaryOperator<List<Rec>>> stable = new LinkedHashMap<>();
        stable.put("bubbleSort", BubbleSort::bubbleSort);
        stable.put("insertionSort", InsertionSort::insertionSort);
        stable.put("mergeSort", MergeSort::mergeSort);
        stable.put("timSort", TimSort::timSort);
        stable.put("countingSort", r -> CountingSort.countingSortByKey(r, Rec::key));
        stable.put("radixSort", r -> RadixSort.radixSortByKey(r, Rec::key));
        stable.put("bucketSort", r -> BucketSort.bucketSortByKey(r, Rec::key)); // stable too, as implemented
        for (int trial = 0; trial < 60; trial++) {
            List<Rec> input = new ArrayList<>();
            int n = random.nextInt(150);
            for (int i = 0; i < n; i++) {
                input.add(new Rec(random.nextInt(9) - 4, i));
            }
            List<Rec> expected = new ArrayList<>(input);
            expected.sort(null); // List.sort is stable
            for (Map.Entry<String, UnaryOperator<List<Rec>>> sort : stable.entrySet()) {
                assertEquals(expected, sort.getValue().apply(input), sort.getKey() + " on trial " + trial);
            }
        }
    }
}
