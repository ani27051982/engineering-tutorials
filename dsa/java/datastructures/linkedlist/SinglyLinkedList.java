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

    /**
     * Demo of the three linked lists in this lesson: singly (push/pop at both ends, in-place
     * reverse), doubly (O(1) pop at the back, walking backwards, insert by index) and circular
     * (rotation and the Josephus problem). Ends with an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.linkedlist.SinglyLinkedList}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Singly linked list ==");
        SinglyLinkedList<Integer> list = new SinglyLinkedList<>();
        list.pushBack(2);
        list.pushFront(1);
        list.pushBack(3);
        list.pushBack(4);
        System.out.println("pushBack 2, pushFront 1, pushBack 3, 4 -> " + list + " (size " + list.size() + ")");
        System.out.println("peekFront -> " + list.peekFront() + ", find(3) -> " + list.find(3) + ", find(9) -> " + list.find(9));
        list.reverse();
        System.out.println("reverse -> " + list);
        System.out.println("remove(2) -> " + list.remove(2) + ", now " + list);
        // popBack walks the whole list to find the new tail: O(n) without a prev pointer.
        System.out.println("popBack -> " + list.popBack() + ", popFront -> " + list.popFront() + ", now " + list);

        System.out.println("== Doubly linked list ==");
        DoublyLinkedList<Integer> d = new DoublyLinkedList<>();
        d.pushBack(1);
        d.pushBack(3);
        d.pushFront(0);
        d.insert(2, 2);
        System.out.println("pushBack 1, 3, pushFront 0, insert(2, 2) -> " + d.toList());
        System.out.println("get(2) -> " + d.get(2) + ", toListReverse -> " + d.toListReverse());
        // The prev pointer makes popBack O(1).
        System.out.println("popBack -> " + d.popBack() + ", removeAt(0) -> " + d.removeAt(0) + ", now " + d.toList());
        d.reverse();
        System.out.println("reverse -> " + d.toList() + ", peekFront " + d.peekFront() + ", peekBack " + d.peekBack());

        System.out.println("== Circular linked list ==");
        CircularLinkedList<String> turns = new CircularLinkedList<>();
        for (String p : List.of("ann", "bob", "cy")) {
            turns.pushBack(p);
        }
        System.out.println("pushBack ann, bob, cy -> " + turns.toList());
        turns.rotate(1);
        System.out.println("rotate(1) -> " + turns.toList() + " (next player's turn)");
        System.out.println("cycle(5) -> " + turns.cycle(5) + " (wraps around)");
        CircularLinkedList<Integer> circle = new CircularLinkedList<>();
        for (int i = 1; i <= 7; i++) {
            circle.pushBack(i);
        }
        System.out.println("josephus(3) on 1..7 -> elimination order " + circle.josephus(3));

        // Edge case: reversing an empty list is a no-op, not an error.
        SinglyLinkedList<Integer> empty = new SinglyLinkedList<>();
        empty.reverse();
        System.out.println("reverse() on an empty list -> " + empty);
        try {
            empty.popFront();
        } catch (NoSuchElementException e) {
            System.out.println("popFront() on an empty list -> error: " + e.getMessage());
        }
    }
}
