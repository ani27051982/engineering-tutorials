package unit.datastructures.stack;

import datastructures.stack.ArrayStack;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link ArrayStack}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ArrayStackTest {

    @Test
    void emptyStack() {
        ArrayStack<Integer> s = new ArrayStack<>();
        assertTrue(s.isEmpty());
        assertEquals(0, s.size());
        assertThrows(NoSuchElementException.class, s::pop);
        assertThrows(NoSuchElementException.class, s::peek);
    }

    @Test
    void lastInFirstOut() {
        ArrayStack<String> s = new ArrayStack<>();
        s.push("a");
        s.push("b");
        s.push("c");
        assertEquals("c", s.peek());
        assertEquals("c", s.pop());
        assertEquals("b", s.pop());
        assertEquals(1, s.size());
        assertFalse(s.isEmpty());
    }

    @Test
    void peekDoesNotRemove() {
        ArrayStack<Integer> s = new ArrayStack<>();
        s.push(1);
        s.peek();
        assertEquals(1, s.size());
    }

    @Test
    void growsPastInitialCapacity() {
        ArrayStack<Integer> s = new ArrayStack<>();
        for (int i = 0; i < 100; i++) {
            s.push(i);
        }
        for (int i = 99; i >= 0; i--) {
            assertEquals(i, s.pop());
        }
        assertTrue(s.isEmpty());
    }
}
