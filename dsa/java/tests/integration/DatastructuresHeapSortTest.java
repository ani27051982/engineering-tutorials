package integration;

import algorithms.sorting.heapsort.HeapSort;
import algorithms.sorting.mergesort.MergeSort;
import datastructures.heap.MaxHeap;
import datastructures.heap.MinHeap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Heap sort built from the heap lesson equals the sorting lessons' output.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class DatastructuresHeapSortTest {

    @Test
    @DisplayName("draining a MinHeap equals HeapSort and MergeSort; a MaxHeap gives the reverse")
    void heapDrainEqualsSortingLessons() {
        Random random = new Random(2026);
        for (int round = 0; round < 200; round++) {
            int n = random.nextInt(120);
            List<Integer> input = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                input.add(random.nextInt(60) - 30); // plenty of duplicates
            }
            MinHeap<Integer> min = new MinHeap<>();
            min.heapify(input);
            List<Integer> ascending = min.drain();
            assertEquals(HeapSort.heapSort(input), ascending);
            assertEquals(MergeSort.mergeSort(input), ascending);

            MaxHeap<Integer> max = new MaxHeap<>();
            input.forEach(max::push);
            List<Integer> descending = max.drain();
            Collections.reverse(descending);
            assertEquals(ascending, descending);
        }
    }
}
