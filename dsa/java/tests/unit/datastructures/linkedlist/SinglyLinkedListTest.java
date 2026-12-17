package unit.datastructures.linkedlist;

import datastructures.linkedlist.SinglyLinkedList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link SinglyLinkedList}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SinglyLinkedListTest {

    private static SinglyLinkedList<Integer> of(int... values) {
        SinglyLinkedList<Integer> list = new SinglyLinkedList<>();
        for (int v : values) {
            list.pushBack(v);
        }
        return list;
    }

    @Test
    void emptyListThrowsOnPopAndPeek() {
        SinglyLinkedList<Integer> list = new SinglyLinkedList<>();
        assertTrue(list.isEmpty());
        assertThrows(NoSuchElementException.class, list::popFront);
        assertThrows(NoSuchElementException.class, list::popBack);
        assertThrows(NoSuchElementException.class, list::peekFront);
    }

    @Test
    void pushBothEnds() {
        SinglyLinkedList<Integer> list = new SinglyLinkedList<>();
        list.pushBack(2);
        list.pushFront(1);
        list.pushBack(3);
        assertEquals(List.of(1, 2, 3), list.toList());
        assertEquals(1, list.peekFront());
        assertEquals(3, list.size());
    }

    @Test
    void popFromBothEnds() {
        SinglyLinkedList<Integer> list = of(1, 2, 3);
        assertEquals(1, list.popFront());
        assertEquals(3, list.popBack());
        assertEquals(List.of(2), list.toList());
    }

    @Test
    @DisplayName("after popping the last node, pushBack still works (tail was reset)")
    void tailIsResetWhenEmptied() {
        SinglyLinkedList<Integer> list = of(1);
        list.popFront();
        list.pushBack(7);
        assertEquals(List.of(7), list.toList());
        list.popBack();
        list.pushBack(8);
        list.pushBack(9);
        assertEquals(List.of(8, 9), list.toList());
    }

    @Test
    void findReturnsFirstIndexOrMinusOne() {
        SinglyLinkedList<Integer> list = of(5, 7, 5);
        assertEquals(0, list.find(5));
        assertEquals(1, list.find(7));
        assertEquals(-1, list.find(9));
    }

    @Test
    void removeDeletesFirstOccurrenceOnly() {
        SinglyLinkedList<Integer> list = of(5, 7, 5);
        assertTrue(list.remove(5));
        assertEquals(List.of(7, 5), list.toList());
        assertFalse(list.remove(42));
        assertEquals(2, list.size());
    }

    @Test
    @DisplayName("removing the tail moves the tail pointer back")
    void removeTailUpdatesTail() {
        SinglyLinkedList<Integer> list = of(1, 2, 3);
        assertTrue(list.remove(3));
        list.pushBack(4);
        assertEquals(List.of(1, 2, 4), list.toList());
    }

    @Test
    @DisplayName("reverse flips the order and swaps head and tail")
    void reverseInPlace() {
        SinglyLinkedList<Integer> list = of(1, 2, 3, 4);
        list.reverse();
        assertEquals(List.of(4, 3, 2, 1), list.toList());
        list.pushBack(0); // proves the tail now points at the old head
        assertEquals(List.of(4, 3, 2, 1, 0), list.toList());
        assertEquals(4, list.popFront());
    }

    @Test
    void reverseOfEmptyAndSingleton() {
        SinglyLinkedList<Integer> empty = new SinglyLinkedList<>();
        empty.reverse();
        assertEquals(List.of(), empty.toList());
        SinglyLinkedList<Integer> one = of(1);
        one.reverse();
        assertEquals(List.of(1), one.toList());
        assertEquals(1, one.popBack());
    }
}
