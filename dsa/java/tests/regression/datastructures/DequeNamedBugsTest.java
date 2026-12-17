package regression.datastructures;

import datastructures.queue.CircularDeque;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named regression tests for {@link CircularDeque}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DequeNamedBugsTest {

    /** {@code (head - 1) % capacity} is -1 in Java when head is 0: an ArrayIndexOutOfBounds. */
    @Test
    void dequePushFrontWrapsBelowZero() {
        CircularDeque<Integer> d = new CircularDeque<>();
        d.pushFront(1);
        d.pushFront(2);
        assertEquals(List.of(2, 1), d.toList());
        assertEquals(4, d.capacity());
        assertEquals(1, d.peekBack());
    }

    /** Growing by copying the raw array kept the wrap point, scrambling the order. */
    @Test
    void dequeGrowWhileWrappedKeepsOrder() {
        CircularDeque<Integer> d = new CircularDeque<>();
        d.pushBack(3);
        d.pushBack(4);
        d.pushFront(2);
        d.pushFront(1); // full and wrapped: head is at slot 2
        d.pushBack(5); // grows
        d.pushFront(0);
        assertEquals(8, d.capacity());
        assertEquals(List.of(0, 1, 2, 3, 4, 5), d.toList());
        assertEquals(5, d.popBack());
        assertEquals(0, d.popFront());
    }

    /** popBack must read slot {@code (head + size - 1) mod capacity}, not {@code size - 1}. */
    @Test
    void dequePopBackIndexUsesHeadPlusSizeMinusOne() {
        CircularDeque<Integer> d = new CircularDeque<>();
        d.pushBack(10);
        d.pushBack(20);
        d.popFront(); // head moves to slot 1
        d.pushBack(30);
        assertEquals(30, d.popBack());
        assertEquals(20, d.popBack());
        d.pushFront(5); // head wraps to the top of the buffer
        d.pushBack(6);
        assertEquals(6, d.popBack());
        assertEquals(5, d.popBack());
    }
}
