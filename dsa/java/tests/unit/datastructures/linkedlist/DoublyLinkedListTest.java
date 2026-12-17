package unit.datastructures.linkedlist;

import datastructures.linkedlist.DoublyLinkedList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link DoublyLinkedList}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DoublyLinkedListTest {

    private static DoublyLinkedList<Integer> of(int... values) {
        DoublyLinkedList<Integer> l = new DoublyLinkedList<>();
        for (int v : values) {
            l.pushBack(v);
        }
        return l;
    }

    /** Both directions must always agree: the back links are consistent. */
    private static void assertLinks(DoublyLinkedList<Integer> l) {
        List<Integer> backwards = l.toListReverse();
        Collections.reverse(backwards);
        assertEquals(l.toList(), backwards);
        assertEquals(l.size(), l.toList().size());
    }

    @Test
    void emptyListErrors() {
        DoublyLinkedList<Integer> l = new DoublyLinkedList<>();
        assertTrue(l.isEmpty());
        assertThrows(NoSuchElementException.class, l::popFront);
        assertThrows(NoSuchElementException.class, l::popBack);
        assertThrows(NoSuchElementException.class, l::peekFront);
        assertThrows(NoSuchElementException.class, l::peekBack);
        assertThrows(IndexOutOfBoundsException.class, () -> l.get(0));
        assertThrows(IndexOutOfBoundsException.class, () -> l.removeAt(0));
        assertEquals(-1, l.find(1));
        assertFalse(l.remove(1));
        l.reverse();
        assertEquals(List.of(), l.toListReverse());
    }

    @Test
    void pushAndPopAtBothEnds() {
        DoublyLinkedList<Integer> l = new DoublyLinkedList<>();
        l.pushBack(2);
        l.pushFront(1);
        l.pushBack(3);
        assertEquals(List.of(1, 2, 3), l.toList());
        assertLinks(l);
        assertEquals(1, l.peekFront());
        assertEquals(3, l.peekBack());
        assertEquals(3, l.popBack());
        assertEquals(1, l.popFront());
        assertEquals(List.of(2), l.toListReverse());
    }

    @Test
    void getInsertAndRemoveAtWalkFromEitherEnd() {
        DoublyLinkedList<Integer> l = of(0, 1, 2, 3, 4, 5);
        for (int i = 0; i < 6; i++) {
            assertEquals(i, l.get(i));
        }
        l.insert(0, -1);
        l.insert(7, 6); // index == size appends
        l.insert(5, 99);
        assertEquals(List.of(-1, 0, 1, 2, 3, 99, 4, 5, 6), l.toList());
        assertLinks(l);
        assertEquals(99, l.removeAt(5));
        assertEquals(-1, l.removeAt(0));
        assertEquals(6, l.removeAt(6));
        assertEquals(List.of(0, 1, 2, 3, 4, 5), l.toList());
        assertLinks(l);
    }

    @Test
    @DisplayName("bad indices throw and leave the list unchanged")
    void badIndices() {
        DoublyLinkedList<Integer> l = of(1, 2);
        assertThrows(IndexOutOfBoundsException.class, () -> l.get(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> l.get(2));
        assertThrows(IndexOutOfBoundsException.class, () -> l.insert(3, 9));
        assertThrows(IndexOutOfBoundsException.class, () -> l.insert(-1, 9));
        assertThrows(IndexOutOfBoundsException.class, () -> l.removeAt(2));
        assertEquals(List.of(1, 2), l.toList());
        assertLinks(l);
    }

    @Test
    void findAndRemoveUseFirstOccurrence() {
        DoublyLinkedList<Integer> l = of(4, 7, 4, 7);
        assertEquals(1, l.find(7));
        assertTrue(l.remove(7));
        assertEquals(List.of(4, 4, 7), l.toList());
        assertTrue(l.remove(7)); // the tail
        assertEquals(4, l.peekBack());
        assertFalse(l.remove(7));
        assertLinks(l);
    }

    @Test
    void reverseInPlace() {
        DoublyLinkedList<Integer> l = of(1, 2, 3);
        l.reverse();
        assertEquals(List.of(3, 2, 1), l.toList());
        assertLinks(l);
        l.pushFront(4);
        l.pushBack(0);
        assertEquals(List.of(4, 3, 2, 1, 0), l.toList());
        DoublyLinkedList<Integer> one = of(9);
        one.reverse();
        assertEquals(List.of(9), one.toListReverse());
    }

    @Test
    @DisplayName("random operations agree with ArrayList")
    void matchesArrayList() {
        Random random = new Random(7);
        DoublyLinkedList<Integer> l = new DoublyLinkedList<>();
        List<Integer> model = new ArrayList<>();
        for (int step = 0; step < 2000; step++) {
            int op = random.nextInt(6);
            int value = random.nextInt(20);
            if (op == 0) {
                int i = random.nextInt(model.size() + 1);
                l.insert(i, value);
                model.add(i, value);
            } else if (op == 1 && !model.isEmpty()) {
                int i = random.nextInt(model.size());
                assertEquals(model.remove(i), l.removeAt(i));
            } else if (op == 2) {
                assertEquals(model.remove(Integer.valueOf(value)), l.remove(value));
            } else if (op == 3) {
                l.pushFront(value);
                model.add(0, value);
            } else if (op == 4 && !model.isEmpty()) {
                assertEquals(model.remove(model.size() - 1), l.popBack());
            } else {
                assertEquals(model.indexOf(value), l.find(value));
            }
        }
        assertEquals(model, l.toList());
        assertLinks(l);
    }
}
