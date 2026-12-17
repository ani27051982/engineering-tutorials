package integration;

import algorithms.sorting.mergesort.MergeSort;
import datastructures.array.DynamicArray;
import datastructures.linkedlist.SinglyLinkedList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Linked list, dynamic array and merge sort: values survive a round trip
 * through all three.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class DatastructuresLinkedListArrayMergeSortTest {

    @Test
    @DisplayName("linked list -> dynamic array -> merge sort round trip keeps every element")
    void linkedListToArrayToSortedList() {
        Random random = new Random(5);
        SinglyLinkedList<Integer> list = new SinglyLinkedList<>();
        List<Integer> reference = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            int v = random.nextInt(100);
            if (random.nextBoolean()) {
                list.pushFront(v);
                reference.add(0, v);
            } else {
                list.pushBack(v);
                reference.add(v);
            }
        }
        DynamicArray<Integer> array = new DynamicArray<>();
        while (!list.isEmpty()) {
            array.push(list.popFront());
        }
        assertEquals(reference, array.toList(), "order survives the list -> array move");

        List<Integer> sorted = MergeSort.mergeSort(array.toList());
        Collections.sort(reference);
        assertEquals(reference, sorted);

        // ...and back into a linked list, which must hold the same sorted sequence.
        SinglyLinkedList<Integer> back = new SinglyLinkedList<>();
        sorted.forEach(back::pushBack);
        assertEquals(sorted, back.toList());
        assertTrue(list.isEmpty());
    }
}
