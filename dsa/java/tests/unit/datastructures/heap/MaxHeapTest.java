package unit.datastructures.heap;

import datastructures.heap.MaxHeap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link MaxHeap}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MaxHeapTest {

    @Test
    void emptyHeap() {
        MaxHeap<Integer> h = new MaxHeap<>();
        assertTrue(h.isEmpty());
        assertThrows(NoSuchElementException.class, h::pop);
        assertThrows(NoSuchElementException.class, h::peek);
        assertEquals(List.of(), h.drain());
    }

    @Test
    void pushPopPeekWithDuplicates() {
        MaxHeap<Integer> h = new MaxHeap<>();
        for (int v : new int[] {5, 1, 9, 1, 5}) {
            h.push(v);
        }
        assertEquals(5, h.size());
        assertEquals(9, h.peek());
        assertEquals(9, h.pop());
        List<Integer> expected = new ArrayList<>(List.of(5, 1, 9, 1, 5));
        expected.remove(Integer.valueOf(9)); // the one already popped
        expected.sort(Comparator.reverseOrder());
        assertEquals(expected, h.drain());
        assertTrue(h.isEmpty());
    }

    @Test
    @DisplayName("heapify replaces the contents")
    void heapifyReplaces() {
        MaxHeap<Integer> h = new MaxHeap<>();
        h.push(100);
        h.heapify(List.of(3, 9, 1, 7));
        assertEquals(4, h.size());
        assertEquals(9, h.peek());
        h.heapify(List.of());
        assertTrue(h.isEmpty());
    }

    @Test
    @DisplayName("drain sorts random input like List.sort")
    void drainSorts() {
        Random random = new Random(3);
        for (int n = 0; n < 60; n++) {
            List<Integer> values = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                values.add(random.nextInt(50) - 25);
            }
            MaxHeap<Integer> pushed = new MaxHeap<>();
            values.forEach(pushed::push);
            MaxHeap<Integer> heapified = new MaxHeap<>();
            heapified.heapify(values);
            List<Integer> expected = new ArrayList<>(values);
            expected.sort(Comparator.reverseOrder());
            assertEquals(expected, pushed.drain());
            assertEquals(expected, heapified.drain());
        }
    }

    @Test
    void worksWithStrings() {
        MaxHeap<String> h = new MaxHeap<>();
        h.heapify(List.of("pear", "apple", "fig"));
        assertEquals(3, h.drain().size());
    }
}
