package regression.datastructures;

import datastructures.heap.MaxHeap;
import datastructures.heap.MinHeap;
import datastructures.heap.StablePriorityQueue;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Named regression tests for the heaps and the stable priority queue.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class HeapNamedBugsTest {

    /** pop() on a one-element heap moved the "last" element to the root and sifted a stale copy. */
    @Test
    void heapPopLastElement() {
        MinHeap<Integer> h = new MinHeap<>();
        h.push(5);
        assertEquals(5, h.pop());
        assertTrue(h.isEmpty());
        h.push(3);
        assertEquals(3, h.peek());
        assertEquals(1, h.size());
    }

    /**
     * siftDown that swapped with the LEFT child whenever it beat the parent put a larger value
     * above a smaller sibling (smaller one for the max-heap).
     */
    @Test
    void heapSiftDownPicksSmallerChild() {
        MinHeap<Integer> min = new MinHeap<>();
        min.heapify(List.of(9, 5, 1, 7, 8, 2, 3));
        assertEquals(List.of(1, 2, 3, 5, 7, 8, 9), min.drain());
        MaxHeap<Integer> max = new MaxHeap<>();
        max.heapify(List.of(1, 5, 9, 3, 2, 8, 7));
        assertEquals(List.of(9, 8, 7, 5, 3, 2, 1), max.drain());
    }

    /** Ten equal priorities must come out in insertion order; a bare heap scrambles them. */
    @Test
    void priorityQueueEqualPrioritiesAreFifo() {
        StablePriorityQueue<String> q = new StablePriorityQueue<>();
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            q.push(7, "job" + i);
            expected.add("job" + i);
        }
        q.push(1, "urgent");
        assertEquals("urgent", q.pop().value());
        assertEquals(expected, q.drain().stream().map(StablePriorityQueue.Item::value).toList());
    }
}
