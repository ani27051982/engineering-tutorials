package unit.datastructures.queue;

import datastructures.queue.CircularQueue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link CircularQueue}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CircularQueueTest {

    @Test
    void emptyQueue() {
        CircularQueue<Integer> q = new CircularQueue<>();
        assertTrue(q.isEmpty());
        assertThrows(NoSuchElementException.class, q::dequeue);
        assertThrows(NoSuchElementException.class, q::peek);
    }

    @Test
    void firstInFirstOut() {
        CircularQueue<Integer> q = new CircularQueue<>();
        q.enqueue(1);
        q.enqueue(2);
        q.enqueue(3);
        assertEquals(1, q.peek());
        assertEquals(1, q.dequeue());
        assertEquals(2, q.dequeue());
        assertEquals(1, q.size());
    }

    @Test
    @DisplayName("wrapping around the end of the buffer does not grow it")
    void wrapsWithoutGrowing() {
        CircularQueue<Integer> q = new CircularQueue<>();
        for (int round = 0; round < 10; round++) {
            q.enqueue(round);
            q.enqueue(round + 100);
            assertEquals(round, q.dequeue());
            assertEquals(round + 100, q.dequeue());
        }
        assertEquals(4, q.capacity());
    }

    @Test
    @DisplayName("growing while wrapped keeps FIFO order")
    void growWhileWrappedKeepsOrder() {
        CircularQueue<Integer> q = new CircularQueue<>();
        q.enqueue(1);
        q.enqueue(2);
        q.enqueue(3);
        q.dequeue();
        q.dequeue(); // head is now at index 2
        for (int i = 4; i <= 8; i++) {
            q.enqueue(i); // wraps, then forces a grow
        }
        assertEquals(8, q.capacity());
        for (int expected = 3; expected <= 8; expected++) {
            assertEquals(expected, q.dequeue());
        }
        assertTrue(q.isEmpty());
    }
}
