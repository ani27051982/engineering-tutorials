package unit.datastructures.linkedlist;

import datastructures.linkedlist.CircularLinkedList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link CircularLinkedList}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CircularLinkedListTest {

    private static CircularLinkedList<Integer> of(int... values) {
        CircularLinkedList<Integer> l = new CircularLinkedList<>();
        for (int v : values) {
            l.pushBack(v);
        }
        return l;
    }

    @Test
    void emptyList() {
        CircularLinkedList<Integer> l = new CircularLinkedList<>();
        assertTrue(l.isEmpty());
        assertThrows(NoSuchElementException.class, l::popFront);
        assertThrows(NoSuchElementException.class, l::peekFront);
        assertThrows(NoSuchElementException.class, l::peekBack);
        assertEquals(List.of(), l.cycle(5));
        assertEquals(List.of(), l.josephus(2));
        assertEquals(-1, l.find(1));
        assertFalse(l.remove(1));
        l.rotate(3); // no-op
        assertEquals(List.of(), l.toList());
    }

    @Test
    @DisplayName("argument errors are checked even on an empty list")
    void argumentErrors() {
        CircularLinkedList<Integer> empty = new CircularLinkedList<>();
        assertThrows(IllegalArgumentException.class, () -> empty.rotate(-1));
        assertThrows(IllegalArgumentException.class, () -> empty.josephus(0));
        assertThrows(IllegalArgumentException.class, () -> empty.cycle(-1));
        CircularLinkedList<Integer> l = of(1, 2, 3);
        assertThrows(IllegalArgumentException.class, () -> l.rotate(-2));
        assertThrows(IllegalArgumentException.class, () -> l.josephus(0));
        assertEquals(List.of(1, 2, 3), l.toList()); // unchanged
    }

    @Test
    void pushFrontAndBack() {
        CircularLinkedList<Integer> l = new CircularLinkedList<>();
        l.pushBack(2);
        l.pushFront(1);
        l.pushBack(3);
        assertEquals(List.of(1, 2, 3), l.toList());
        assertEquals(1, l.peekFront());
        assertEquals(3, l.peekBack());
        assertEquals(1, l.popFront());
        assertEquals(List.of(2, 3), l.toList());
    }

    @Test
    void rotateAndCycle() {
        CircularLinkedList<Integer> l = of(1, 2, 3, 4, 5);
        l.rotate(2);
        assertEquals(List.of(3, 4, 5, 1, 2), l.toList());
        assertEquals(2, l.peekBack());
        l.rotate(0);
        l.rotate(5);
        assertEquals(List.of(3, 4, 5, 1, 2), l.toList());
        assertEquals(List.of(1, 2, 3, 1, 2, 3, 1), of(1, 2, 3).cycle(7));
        assertEquals(List.of(), of(1).cycle(0));
    }

    @Test
    void findAndRemove() {
        CircularLinkedList<Integer> l = of(5, 6, 5, 7);
        assertEquals(0, l.find(5));
        assertEquals(3, l.find(7));
        assertTrue(l.remove(5)); // the head
        assertEquals(List.of(6, 5, 7), l.toList());
        assertTrue(l.remove(7)); // the tail
        assertEquals(5, l.peekBack());
        assertFalse(l.remove(42));
        l.pushBack(8);
        assertEquals(List.of(6, 5, 8), l.toList());
    }

    @Test
    @DisplayName("Josephus: 1..7 with k = 3, and the list is empty afterwards")
    void josephus() {
        CircularLinkedList<Integer> l = of(1, 2, 3, 4, 5, 6, 7);
        assertEquals(List.of(3, 6, 2, 7, 5, 1, 4), l.josephus(3));
        assertTrue(l.isEmpty());
        assertEquals(List.of(1, 2, 3), of(1, 2, 3).josephus(1));
        assertEquals(List.of(9), of(9).josephus(4));
    }

    @Test
    @DisplayName("Josephus agrees with a simulation on an ArrayList")
    void josephusMatchesSimulation() {
        for (int n = 1; n <= 12; n++) {
            for (int k = 1; k <= 6; k++) {
                List<Integer> people = new ArrayList<>();
                CircularLinkedList<Integer> l = new CircularLinkedList<>();
                for (int i = 1; i <= n; i++) {
                    people.add(i);
                    l.pushBack(i);
                }
                List<Integer> expected = new ArrayList<>();
                int index = 0;
                while (!people.isEmpty()) {
                    index = (index + k - 1) % people.size();
                    expected.add(people.remove(index));
                }
                assertEquals(expected, l.josephus(k), "n=" + n + " k=" + k);
            }
        }
    }
}
