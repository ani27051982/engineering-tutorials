package regression.datastructures;

import datastructures.linkedlist.CircularLinkedList;
import datastructures.linkedlist.DoublyLinkedList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Named regression tests for the doubly and circular linked lists.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LinkedListVariantsNamedBugsTest {

    /**
     * Popping the only node with code that patches just one end left the other end pointing at
     * the removed node, so toListReverse still showed it and the next push linked onto it.
     */
    @Test
    void doublyPopLastNodeClearsBothHeadAndTail() {
        DoublyLinkedList<Integer> l = new DoublyLinkedList<>();
        l.pushBack(7);
        assertEquals(7, l.popFront());
        assertEquals(List.of(), l.toList());
        assertEquals(List.of(), l.toListReverse());
        l.pushBack(8);
        assertEquals(8, l.popBack());
        assertEquals(List.of(), l.toListReverse());
        assertThrows(NoSuchElementException.class, l::peekBack);
        l.pushFront(9);
        assertEquals(List.of(9), l.toListReverse());
    }

    /** insert() in the middle forgot {@code after.prev = node}, so walking backwards skipped it. */
    @Test
    void doublyInsertMiddleFixesBothBackLinks() {
        DoublyLinkedList<Integer> l = new DoublyLinkedList<>();
        for (int v : new int[] {1, 2, 4, 5}) {
            l.pushBack(v);
        }
        l.insert(2, 3);
        l.insert(1, 9); // the first half: nodeAt walks from the head
        assertEquals(List.of(1, 9, 2, 3, 4, 5), l.toList());
        assertEquals(List.of(5, 4, 3, 2, 9, 1), l.toListReverse());
    }

    /** reverse() that only flipped the links but kept head/tail lost the whole list. */
    @Test
    void doublyReverseSwapsHeadAndTail() {
        DoublyLinkedList<Integer> l = new DoublyLinkedList<>();
        for (int v = 1; v <= 4; v++) {
            l.pushBack(v);
        }
        l.reverse();
        assertEquals(4, l.peekFront());
        assertEquals(1, l.peekBack());
        assertEquals(List.of(4, 3, 2, 1), l.toList());
        assertEquals(List.of(1, 2, 3, 4), l.toListReverse());
        l.pushBack(0);
        assertEquals(List.of(4, 3, 2, 1, 0), l.toList());
    }

    /**
     * Removing the tail node of a ring without moving {@code tail} back left it pointing at a
     * detached node: peekBack returned the removed value and pushBack vanished.
     */
    @Test
    void circularRemoveTailMovesTailBack() {
        CircularLinkedList<Integer> l = new CircularLinkedList<>();
        for (int v = 1; v <= 3; v++) {
            l.pushBack(v);
        }
        assertTrue(l.remove(3));
        assertEquals(2, l.peekBack());
        l.pushBack(4);
        assertEquals(List.of(1, 2, 4), l.toList());
        assertEquals(List.of(1, 2, 4, 1), l.cycle(4));
    }

    /** A single node must point to itself, and popping it must leave {@code tail = null}. */
    @Test
    void circularSingleNodePointsToItself() {
        CircularLinkedList<String> l = new CircularLinkedList<>();
        l.pushBack("x");
        assertEquals(List.of("x", "x", "x"), l.cycle(3));
        assertEquals("x", l.popFront());
        assertTrue(l.isEmpty());
        assertEquals(List.of(), l.cycle(3));
        assertThrows(NoSuchElementException.class, l::peekBack);
        l.pushFront("y");
        assertEquals(List.of("y", "y"), l.cycle(2));
    }

    /** rotate(k) must use k mod size: rotate(13) on 5 elements equals rotate(3), and is fast. */
    @Test
    void circularRotateUsesKModSize() {
        CircularLinkedList<Integer> l = new CircularLinkedList<>();
        for (int v = 1; v <= 5; v++) {
            l.pushBack(v);
        }
        l.rotate(13);
        assertEquals(List.of(4, 5, 1, 2, 3), l.toList());
        l.rotate(Integer.MAX_VALUE); // would take seconds without the modulo
        assertEquals(5, l.size());
    }
}
