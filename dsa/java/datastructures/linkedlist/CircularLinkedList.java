package datastructures.linkedlist;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * A circular singly linked list: the last node points back to the first, so the nodes form a
 * ring. Only a {@code tail} pointer is stored; the head is always {@code tail.next}.
 *
 * <p>Why only the tail? From the tail both ends are one step away: the back is {@code tail}
 * and the front is {@code tail.next}. A head-only ring would need a full walk to reach the
 * back. With the tail, {@link #pushBack} is just "push at the front, then move the tail one
 * step forward", and {@link #rotate} just moves the tail.
 *
 * <p>Invariants:
 * <ul>
 *   <li>The list is empty exactly when {@code tail == null}.</li>
 *   <li>Otherwise following {@code next} from {@code tail.next} visits all {@code size} nodes
 *       and returns to {@code tail.next}; a single node points to itself.</li>
 * </ul>
 *
 * <p>Complexity: pushFront, pushBack, popFront, peekFront, peekBack, size O(1);
 * rotate O(k mod n); cycle O(count); find, remove, toList O(n); josephus O(n * k).
 * Space O(n).
 *
 * @param <T> element type; {@code null} elements are allowed
 *
 * @author Animesh Kumar Dubey
 */
public final class CircularLinkedList<T> {

    /** One link; {@code next} is never {@code null} while the node is in the ring. */
    private static final class Node<T> {
        T value;
        Node<T> next;

        Node(T value) {
            this.value = value;
        }
    }

    private Node<T> tail;
    private int size;

    /** Creates an empty list. */
    public CircularLinkedList() {
    }

    /**
     * Adds {@code value} as the new head. O(1).
     *
     * @param value the element to add
     */
    public void pushFront(T value) {
        Node<T> node = new Node<>(value);
        if (tail == null) {
            node.next = node; // a ring of one points to itself
            tail = node;
        } else {
            node.next = tail.next; // new node goes between tail and old head
            tail.next = node;
        }
        size++;
    }

    /**
     * Adds {@code value} as the new tail: push it at the front, then move the tail onto it.
     * O(1).
     *
     * @param value the element to add
     */
    public void pushBack(T value) {
        pushFront(value);
        tail = tail.next;
    }

    /**
     * Removes and returns the head. O(1).
     *
     * @return the removed value
     * @throws NoSuchElementException if the list is empty
     */
    public T popFront() {
        requireNonEmpty();
        return removeAfter(tail);
    }

    /**
     * Returns the head without removing it. O(1).
     *
     * @return the first value
     * @throws NoSuchElementException if the list is empty
     */
    public T peekFront() {
        requireNonEmpty();
        return tail.next.value;
    }

    /**
     * Returns the tail without removing it. O(1).
     *
     * @return the last value
     * @throws NoSuchElementException if the list is empty
     */
    public T peekBack() {
        requireNonEmpty();
        return tail.value;
    }

    /**
     * Moves the head forward {@code k} steps: {@code [1,2,3,4,5]} rotated by 2 is
     * {@code [3,4,5,1,2]}. Only the tail pointer moves, {@code k mod size} times, so a huge
     * {@code k} costs no more than one lap. A no-op on an empty list. O(k mod n).
     *
     * @param k number of steps, {@code k >= 0}
     * @throws IllegalArgumentException if {@code k < 0} (checked even when the list is empty)
     */
    public void rotate(int k) {
        if (k < 0) {
            throw new IllegalArgumentException("k must be >= 0, got " + k);
        }
        if (tail == null) {
            return;
        }
        for (int step = k % size; step > 0; step--) {
            tail = tail.next;
        }
    }

    /**
     * The first {@code count} values met when walking from the head, wrapping around the ring:
     * {@code [1,2,3]} and 7 give {@code [1,2,3,1,2,3,1]}. An empty list gives {@code []}.
     * O(count).
     *
     * @param count how many values to collect, {@code count >= 0}
     * @return a new list
     * @throws IllegalArgumentException if {@code count < 0}
     */
    public List<T> cycle(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0, got " + count);
        }
        List<T> out = new ArrayList<>();
        if (tail == null) {
            return out;
        }
        Node<T> n = tail.next;
        for (int i = 0; i < count; i++) {
            out.add(n.value);
            n = n.next;
        }
        return out;
    }

    /**
     * Index (from the head) of the first element equal to {@code value}. O(n).
     *
     * @param value the value to look for
     * @return its index, or {@code -1} if absent
     */
    public int find(T value) {
        if (tail == null) {
            return -1;
        }
        Node<T> n = tail.next;
        for (int i = 0; i < size; i++, n = n.next) { // count steps: a ring has no null to stop at
            if (Objects.equals(n.value, value)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Removes the first element (counting from the head) equal to {@code value}. O(n).
     *
     * @param value the value to remove
     * @return {@code true} if an element was removed
     */
    public boolean remove(T value) {
        if (tail == null) {
            return false;
        }
        Node<T> prev = tail; // in a singly linked ring we remove "the node after prev"
        for (int i = 0; i < size; i++) {
            if (Objects.equals(prev.next.value, value)) {
                removeAfter(prev);
                return true;
            }
            prev = prev.next;
        }
        return false;
    }

    /**
     * Plays the Josephus game: counting starts at the head (which counts as 1), the
     * {@code k}-th node is removed, and counting restarts at the node after it, until nobody is
     * left. Values 1..7 with {@code k = 3} give {@code [3, 6, 2, 7, 5, 1, 4]}. The list is
     * EMPTY afterwards. O(n * k).
     *
     * @param k the counting step, {@code k >= 1}
     * @return the values in elimination order
     * @throws IllegalArgumentException if {@code k < 1} (checked even when the list is empty)
     */
    public List<T> josephus(int k) {
        if (k < 1) {
            throw new IllegalArgumentException("k must be >= 1, got " + k);
        }
        List<T> out = new ArrayList<>(size);
        Node<T> prev = tail; // the node just before the one that counts as 1
        while (size > 0) {
            for (int i = 1; i < k; i++) {
                prev = prev.next;
            }
            out.add(removeAfter(prev)); // prev stays: its new next counts as 1 next round
        }
        return out;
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
     * The values from the head, once round the ring. O(n).
     *
     * @return a new list
     */
    public List<T> toList() {
        return cycle(size);
    }

    /**
     * Unlinks {@code prev.next} and returns its value. Two special cases keep the invariants:
     * removing the only node empties the list ({@code tail = null}), and removing the tail
     * makes its predecessor the new tail (otherwise {@code tail} would be a detached node).
     */
    private T removeAfter(Node<T> prev) {
        Node<T> node = prev.next;
        if (node == prev) {
            tail = null; // it was the only node
        } else {
            prev.next = node.next;
            if (node == tail) {
                tail = prev;
            }
        }
        node.next = null;
        size--;
        return node.value;
    }

    private void requireNonEmpty() {
        if (tail == null) {
            throw new NoSuchElementException("list is empty");
        }
    }
}
