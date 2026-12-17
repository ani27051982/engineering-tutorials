package datastructures.linkedlist;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * A singly linked list that keeps pointers to both its first ({@code head}) and last
 * ({@code tail}) node.
 *
 * <p>The tail pointer makes {@link #pushBack} O(1). It does not help {@link #popBack}: to
 * unlink the last node we need the node <em>before</em> it, and a singly linked node only
 * knows its successor, so popBack walks the list (O(n)). A doubly linked list fixes that at
 * the cost of one more pointer per node.
 *
 * <p>Invariants:
 * <ul>
 *   <li>{@code size == 0} if and only if {@code head == null} and {@code tail == null}.</li>
 *   <li>Otherwise {@code tail} is reachable from {@code head} and {@code tail.next == null}.</li>
 * </ul>
 *
 * <p>Complexity: pushFront, pushBack, popFront, peekFront O(1); popBack, find, remove, reverse,
 * toList O(n). Space O(n).
 *
 * @param <T> element type; {@code null} elements are allowed
 *
 * @author Animesh Kumar Dubey
 */
public final class SinglyLinkedList<T> {

    /** One link in the chain. */
    private static final class Node<T> {
        T value;
        Node<T> next;

        Node(T value) {
            this.value = value;
        }
    }

    private Node<T> head;
    private Node<T> tail;
    private int size;

    /** Creates an empty list. */
    public SinglyLinkedList() {
    }

    /**
     * Adds {@code value} before the first element. O(1).
     *
     * @param value the element to add
     */
    public void pushFront(T value) {
        Node<T> node = new Node<>(value);
        node.next = head;
        head = node;
        if (tail == null) {
            tail = node; // the list was empty: the new node is also the last one
        }
        size++;
    }

    /**
     * Adds {@code value} after the last element. O(1) thanks to the tail pointer.
     *
     * @param value the element to add
     */
    public void pushBack(T value) {
        Node<T> node = new Node<>(value);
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
     * @return the former first element
     * @throws NoSuchElementException if the list is empty
     */
    public T popFront() {
        if (head == null) {
            throw new NoSuchElementException("popFront on an empty list");
        }
        T value = head.value;
        head = head.next;
        if (head == null) {
            tail = null; // keep the invariant: an empty list has no tail either
        }
        size--;
        return value;
    }

    /**
     * Removes and returns the last element. O(n): we must find the second-to-last node.
     *
     * @return the former last element
     * @throws NoSuchElementException if the list is empty
     */
    public T popBack() {
        if (head == null) {
            throw new NoSuchElementException("popBack on an empty list");
        }
        T value = tail.value;
        if (head == tail) {
            head = null;
            tail = null;
        } else {
            Node<T> beforeTail = head;
            while (beforeTail.next != tail) {
                beforeTail = beforeTail.next;
            }
            beforeTail.next = null;
            tail = beforeTail;
        }
        size--;
        return value;
    }

    /**
     * Returns the first element without removing it. O(1).
     *
     * @return the first element
     * @throws NoSuchElementException if the list is empty
     */
    public T peekFront() {
        if (head == null) {
            throw new NoSuchElementException("peekFront on an empty list");
        }
        return head.value;
    }

    /**
     * Returns the index of the first element equal to {@code value}, or -1. O(n).
     *
     * @param value the element to look for
     * @return its index, or -1 if absent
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
     * @param value the element to remove
     * @return {@code true} if an element was removed
     */
    public boolean remove(T value) {
        Node<T> previous = null;
        for (Node<T> n = head; n != null; previous = n, n = n.next) {
            if (Objects.equals(n.value, value)) {
                if (previous == null) {
                    head = n.next;
                } else {
                    previous.next = n.next;
                }
                if (n == tail) {
                    tail = previous; // removing the last node moves the tail back
                }
                size--;
                return true;
            }
        }
        return false;
    }

    /**
     * Reverses the list in place by flipping every {@code next} pointer. O(n) time, O(1)
     * extra space; no nodes are allocated.
     */
    public void reverse() {
        Node<T> previous = null;
        Node<T> current = head;
        tail = head; // the old head becomes the new tail
        while (current != null) {
            Node<T> next = current.next; // remember the rest before we cut the link
            current.next = previous;
            previous = current;
            current = next;
        }
        head = previous;
    }

    /**
     * Number of elements.
     *
     * @return the size
     */
    public int size() {
        return size;
    }

    /**
     * Whether the list has no elements.
     *
     * @return {@code true} if empty
     */
    public boolean isEmpty() {
        return size == 0;
    }

    /**
     * Copies the elements, front to back, into a new list. O(n).
     *
     * @return a new mutable list
     */
    public List<T> toList() {
        List<T> out = new ArrayList<>(size);
        for (Node<T> n = head; n != null; n = n.next) {
            out.add(n.value);
        }
        return out;
    }

    @Override
    public String toString() {
        return toList().toString();
    }
}
