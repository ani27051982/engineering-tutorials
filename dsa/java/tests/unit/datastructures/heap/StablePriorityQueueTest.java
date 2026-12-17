package unit.datastructures.heap;

import datastructures.heap.StablePriorityQueue;
import datastructures.heap.StablePriorityQueue.Item;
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
 * Unit tests for {@link StablePriorityQueue}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StablePriorityQueueTest {

    @Test
    void emptyQueue() {
        StablePriorityQueue<String> q = new StablePriorityQueue<>();
        assertTrue(q.isEmpty());
        assertThrows(NoSuchElementException.class, q::pop);
        assertThrows(NoSuchElementException.class, q::peek);
        assertEquals(List.of(), q.drain());
    }

    @Test
    void smallestPriorityFirstThenFifo() {
        StablePriorityQueue<String> q = new StablePriorityQueue<>();
        q.push(2, "b1");
        q.push(1, "a1");
        q.push(2, "b2");
        q.push(-5, "neg");
        q.push(1, "a2");
        assertEquals(new Item<>(-5, "neg"), q.peek());
        assertEquals(5, q.size());
        assertEquals(List.of(new Item<>(-5, "neg"), new Item<>(1, "a1"), new Item<>(1, "a2"),
                new Item<>(2, "b1"), new Item<>(2, "b2")), q.drain());
    }

    @Test
    @DisplayName("the sequence counter is never reset: later pushes stay behind earlier ones")
    void sequenceSurvivesPops() {
        StablePriorityQueue<String> q = new StablePriorityQueue<>();
        q.push(1, "x");
        q.push(1, "y");
        assertEquals("x", q.pop().value());
        q.push(1, "z");
        assertEquals(List.of("y", "z"), q.drain().stream().map(Item::value).toList());
    }

    @Test
    @DisplayName("random input comes out like a stable sort by priority")
    void matchesStableSort() {
        Random random = new Random(5);
        StablePriorityQueue<Integer> q = new StablePriorityQueue<>();
        List<Item<Integer>> pushed = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            Item<Integer> item = new Item<>(random.nextInt(5), i);
            pushed.add(item);
            q.push(item.priority(), item.value());
        }
        pushed.sort(Comparator.comparingInt(Item::priority)); // List.sort is stable
        assertEquals(pushed, q.drain());
    }
}
