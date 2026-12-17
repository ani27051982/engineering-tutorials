package unit.datastructures.queue;

import datastructures.queue.CircularDeque;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link CircularDeque}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CircularDequeTest {

    @Test
    void emptyDeque() {
        CircularDeque<Integer> d = new CircularDeque<>();
        assertTrue(d.isEmpty());
        assertEquals(4, d.capacity());
        assertThrows(NoSuchElementException.class, d::popFront);
        assertThrows(NoSuchElementException.class, d::popBack);
        assertThrows(NoSuchElementException.class, d::peekFront);
        assertThrows(NoSuchElementException.class, d::peekBack);
        assertThrows(IndexOutOfBoundsException.class, () -> d.get(0));
        assertEquals(List.of(), d.toList());
    }

    @Test
    void bothEnds() {
        CircularDeque<Integer> d = new CircularDeque<>();
        d.pushBack(2);
        d.pushFront(1);
        d.pushBack(3);
        assertEquals(List.of(1, 2, 3), d.toList());
        assertEquals(1, d.get(0));
        assertEquals(3, d.get(2));
        assertThrows(IndexOutOfBoundsException.class, () -> d.get(3));
        assertThrows(IndexOutOfBoundsException.class, () -> d.get(-1));
        assertEquals(3, d.popBack());
        assertEquals(1, d.popFront());
        assertEquals(2, d.peekFront());
        assertEquals(2, d.peekBack());
        assertFalse(d.isEmpty());
    }

    @Test
    @DisplayName("capacity doubles only when full and never shrinks")
    void growth() {
        CircularDeque<Integer> d = new CircularDeque<>();
        for (int i = 0; i < 4; i++) {
            d.pushFront(i);
        }
        assertEquals(4, d.capacity());
        d.pushFront(4);
        assertEquals(8, d.capacity());
        assertEquals(List.of(4, 3, 2, 1, 0), d.toList());
        while (!d.isEmpty()) {
            d.popBack();
        }
        assertEquals(8, d.capacity());
    }

    @Test
    @DisplayName("random operations agree with java.util.ArrayDeque")
    void matchesArrayDeque() {
        Random random = new Random(42);
        CircularDeque<Integer> d = new CircularDeque<>();
        ArrayDeque<Integer> model = new ArrayDeque<>();
        for (int step = 0; step < 5000; step++) {
            int op = random.nextInt(4);
            if (op == 0) {
                d.pushFront(step);
                model.addFirst(step);
            } else if (op == 1) {
                d.pushBack(step);
                model.addLast(step);
            } else if (op == 2 && !model.isEmpty()) {
                assertEquals(model.pollFirst(), d.popFront());
            } else if (!model.isEmpty()) {
                assertEquals(model.pollLast(), d.popBack());
            }
            assertEquals(model.size(), d.size());
        }
        assertEquals(new ArrayList<>(model), d.toList());
    }
}
