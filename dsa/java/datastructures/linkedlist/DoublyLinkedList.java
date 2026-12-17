package datastructures.linkedlist;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * A doubly linked list: every node knows both its successor ({@code next}) and its
 * predecessor ({@code prev}), and the list keeps both ends ({@code head}, {@code tail}).
 *
 * <p>The extra back pointer is what the singly linked list was missing: unlinking a node no
 * longer needs a walk to find the node before it, so {@link #popBack} is O(1), and an index
 * lookup can walk from whichever end is nearer.
 *
 * <p>Invariants (checked by the unit tests through {@link #toList} / {@link #toListReverse}):
 * <ul>
 *   <li>{@code head} and {@code tail} are both {@code null} exactly when {@code size == 0}.</li>
 *   <li>{@code head.prev == null} and {@code tail.next == null}.</li>
 *   <li>For every node {@code n} with a successor, {@code n.next.prev == n}: walking forward
 *       and walking backward visit the same nodes in opposite orders.</li>
 * </ul>
 *
 * <p>Complexity: pushFront, pushBack, popFront, popBack, peekFront, peekBack, size O(1);
 * get, insert, removeAt O(min(i, n - i)) because they start from the nearer end;
 * find, remove, reverse, toList, toListReverse O(n). Space O(n), two pointers per node.
 *
 * @param <T> element type; {@code null} elements are allowed
 *
 * @author Animesh Kumar Dubey
 */
public final class DoublyLinkedList<T> {

    /** One link: a value plus pointers in both directions. */
    private static final class Node<T> {
        T value;
        Node<T> prev;
        Node<T> next;

        Node(T value) {
            this.value = value;
        }
    }

    private Node<T> head;
    private Node<T> tail;
    private int size;

    /** Creates an empty list. */
    public DoublyLinkedList() {
    }

    /**
     * Adds {@code value} before the first element. O(1).
     *
     * @param value the element to add
     */
    public void pushFront(T value) {
        Node<T> node = new Node<>(value);
        node.next = head;
        if (head == null) {
            tail = node; // empty list: the node is both ends
        } else {
            head.prev = node;
        }
        head = node;
        size++;
    }

    /**
     * Adds {@code value} after the last element. O(1).
     *
     * @param value the element to add
     */
    public void pushBack(T value) {
        Node<T> node = new Node<>(value);
        node.prev = tail;
        if (tail == null) {
            head = node;
        } else {
            tail.next = node;
        }
        tail = node;
        size++;
    }

    /**
     * Removes and returns the first element. O(1).
     *
     * @return the removed value
     * @throws NoSuchElementException if the list is empty
     */
    public T popFront() {
        requireNonEmpty();
        return unlink(head);
    }

    /**
     * Removes and returns the last element. O(1), thanks to {@code tail.prev}.
     *
     * @return the removed value
     * @throws NoSuchElementException if the list is empty
     */
    public T popBack() {
        requireNonEmpty();
        return unlink(tail);
    }

    /**
     * Returns the first element without removing it. O(1).
     *
     * @return the first value
     * @throws NoSuchElementException if the list is empty
     */
    public T peekFront() {
        requireNonEmpty();
        return head.value;
    }

    /**
     * Returns the last element without removing it. O(1).
     *
     * @return the last value
     * @throws NoSuchElementException if the list is empty
     */
    public T peekBack() {
        requireNonEmpty();
        return tail.value;
    }

    /**
     * Returns the element at {@code index}. O(min(i, n - i)).
     *
     * @param index 0-based position
     * @return the value there
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < size}
     */
    public T get(int index) {
        Objects.checkIndex(index, size);
        return nodeAt(index).value;
    }

    /**
     * Inserts {@code value} so that it ends up at position {@code index}; {@code index == size}
     * appends. O(min(i, n - i)).
     *
     * @param index 0-based position, {@code 0 <= index <= size}
     * @param value the element to insert
     * @throws IndexOutOfBoundsException unless {@code 0 <= index <= size}
     */
    public void insert(int index, T value) {
        Objects.checkIndex(index, size + 1);
        if (index == 0) {
            pushFront(value);
            return;
        }
        if (index == size) {
            pushBack(value);
            return;
        }
        // Splice between `before` and `after`: four pointers change, two on each side.
        Node<T> after = nodeAt(index);
        Node<T> before = after.prev;
        Node<T> node = new Node<>(value);
        node.prev = before;
        node.next = after;
        before.next = node;
        after.prev = node; // forgetting this breaks toListReverse (named regression test)
        size++;
    }

    /**
     * Removes and returns the element at {@code index}. O(min(i, n - i)).
     *
     * @param index 0-based position
     * @return the removed value
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < size}
     */
    public T removeAt(int index) {
        Objects.checkIndex(index, size);
        return unlink(nodeAt(index));
    }

    /**
     * Index of the first element equal to {@code value}. O(n).
     *
     * @param value the value to look for (compared with {@link Objects#equals})
     * @return its index, or {@code -1} if absent
     */
    public int find(T value) {
        int index = 0;
        for (Node<T> n = head; n != null; n = n.next, index++) {
            if (Objects.equals(n.value, value)) {
                return index;
            }
        }
        return -1;
    }

    /**
     * Removes the first element equal to {@code value}. O(n).
     *
     * @param value the value to remove
     * @return {@code true} if an element was removed, {@code false} if absent
     */
    public boolean remove(T value) {
        for (Node<T> n = head; n != null; n = n.next) {
            if (Objects.equals(n.value, value)) {
                unlink(n);
                return true;
            }
        }
        return false;
    }

    /**
     * Reverses the list in place by swapping {@code prev} and {@code next} in every node and
     * then swapping {@code head} and {@code tail}. No node is created. O(n).
     */
    public void reverse() {
        Node<T> n = head;
        while (n != null) {
            Node<T> oldNext = n.next;
            n.next = n.prev;
            n.prev = oldNext;
            n = oldNext; // continue with the node that WAS next
        }
        Node<T> oldHead = head;
        head = tail;
        tail = oldHead;
    }

    /**
     * Number of elements. O(1).
     *
     * @return the size
     */
    public int size() {
        return size;
    }

    /**
     * Whether the list has no elements. O(1).
     *
     * @return {@code true} if empty
     */
    public boolean isEmpty() {
        return size == 0;
    }

    /**
     * The values from head to tail, following {@code next}. O(n).
     *
     * @return a new list
     */
    public List<T> toList() {
        List<T> out = new ArrayList<>(size);
        for (Node<T> n = head; n != null; n = n.next) {
            out.add(n.value);
        }
        return out;
    }

    /**
     * The values from tail to head, following {@code prev}. Comparing it with
     * {@link #toList} is how the tests check that the back links are right. O(n).
     *
     * @return a new list
     */
    public List<T> toListReverse() {
        List<T> out = new ArrayList<>(size);
        for (Node<T> n = tail; n != null; n = n.prev) {
            out.add(n.value);
        }
        return out;
    }

    /** Walks from the nearer end: at most n/2 steps. Caller checks the index. */
    private Node<T> nodeAt(int index) {
        if (index < size / 2) {
            Node<T> n = head;
            for (int i = 0; i < index; i++) {
                n = n.next;
            }
            return n;
        }
        Node<T> n = tail;
        for (int i = size - 1; i > index; i--) {
            n = n.prev;
        }
        return n;
    }

    /**
     * Unlinks {@code node} and returns its value. Each side is patched independently: a missing
     * neighbour means the node was an end, so that end pointer moves instead. Removing the only
     * node therefore clears BOTH head and tail.
     */
    private T unlink(Node<T> node) {
        if (node.prev == null) {
            head = node.next;
        } else {
            node.prev.next = node.next;
        }
        if (node.next == null) {
            tail = node.prev;
        } else {
            node.next.prev = node.prev;
        }
        node.prev = null;
        node.next = null;
        size--;
        return node.value;
    }

    private void requireNonEmpty() {
        if (size == 0) {
            throw new NoSuchElementException("list is empty");
        }
    }
}
