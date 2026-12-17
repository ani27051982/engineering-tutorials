package datastructures.queue;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * A double-ended queue (deque) on a circular buffer: push, pop and peek at BOTH ends in O(1).
 *
 * <p>It is the {@link CircularQueue} idea extended to the front: the front can move backwards
 * too, wrapping below index 0 to the end of the array. Java's {@code %} keeps the sign of the
 * dividend ({@code -1 % 4 == -1}), so stepping the head back uses {@link Math#floorMod}, which
 * always lands in {@code [0, capacity)}.
 *
 * <p>Invariants:
 * <ul>
 *   <li>The i-th element from the front is {@code buffer[(head + i) mod capacity]} for
 *       {@code 0 <= i < count}; the back is at {@code (head + count - 1) mod capacity}.</li>
 *   <li>Slots not holding an element are {@code null} (so popped values can be collected).</li>
 *   <li>Capacity starts at 4 and only ever doubles, when a push finds the buffer full.</li>
 * </ul>
 *
 * <p>Growing copies the elements in logical order into slots {@code 0..count-1} and resets
 * {@code head} to 0 ("unrolling"): copying the raw array would keep the old wrap point, which
 * is wrong in the bigger array.
 *
 * <p>Complexity: every operation O(1), except a push that grows (O(n), amortised O(1)) and
 * {@link #toList} (O(n)). Space O(n).
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class CircularDeque<T> {

    private static final int INITIAL_CAPACITY = 4;

    private Object[] buffer = new Object[INITIAL_CAPACITY];
    private int head;
    private int count;

    /** Creates an empty deque with capacity 4. */
    public CircularDeque() {
    }

    /**
     * Adds {@code value} at the front. Amortised O(1).
     *
     * @param value the element to add
     */
    public void pushFront(T value) {
        growIfFull();
        // Floored modulo: head 0 steps back to capacity - 1, never to -1.
        head = Math.floorMod(head - 1, buffer.length);
        buffer[head] = value;
        count++;
    }

    /**
     * Adds {@code value} at the back. Amortised O(1).
     *
     * @param value the element to add
     */
    public void pushBack(T value) {
        growIfFull();
        buffer[(head + count) % buffer.length] = value;
        count++;
    }

    /**
     * Removes and returns the front element. O(1).
     *
     * @return the front value
     * @throws NoSuchElementException if the deque is empty
     */
    public T popFront() {
        T value = peekFront();
        buffer[head] = null;
        head = (head + 1) % buffer.length;
        count--;
        return value;
    }

    /**
     * Removes and returns the back element. O(1).
     *
     * @return the back value
     * @throws NoSuchElementException if the deque is empty
     */
    public T popBack() {
        T value = peekBack();
        buffer[backIndex()] = null;
        count--; // the head does not move when popping at the back
        return value;
    }

    /**
     * Returns the front element without removing it. O(1).
     *
     * @return the front value
     * @throws NoSuchElementException if the deque is empty
     */
    public T peekFront() {
        requireNonEmpty();
        return elementAt(head);
    }

    /**
     * Returns the back element without removing it. O(1).
     *
     * @return the back value
     * @throws NoSuchElementException if the deque is empty
     */
    public T peekBack() {
        requireNonEmpty();
        return elementAt(backIndex());
    }

    /**
     * Returns the {@code index}-th element counted from the front. O(1).
     *
     * @param index 0-based position from the front
     * @return the value there
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < size}
     */
    public T get(int index) {
        Objects.checkIndex(index, count);
        return elementAt((head + index) % buffer.length);
    }

    /**
     * Number of elements. O(1).
     *
     * @return the size
     */
    public int size() {
        return count;
    }

    /**
     * Whether the deque has no elements. O(1).
     *
     * @return {@code true} if empty
     */
    public boolean isEmpty() {
        return count == 0;
    }

    /**
     * Length of the backing buffer; exposed so tests can observe growth. O(1).
     *
     * @return the capacity
     */
    public int capacity() {
        return buffer.length;
    }

    /**
     * The elements from front to back. O(n).
     *
     * @return a new list
     */
    public List<T> toList() {
        List<T> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(elementAt((head + i) % buffer.length));
        }
        return out;
    }

    /** Physical slot of the back element: head + count - 1, wrapped. Requires count > 0. */
    private int backIndex() {
        return (head + count - 1) % buffer.length;
    }

    @SuppressWarnings("unchecked") // only T values are ever stored
    private T elementAt(int slot) {
        return (T) buffer[slot];
    }

    /** Doubles the buffer when full, unrolling the elements into slots 0..count-1. */
    private void growIfFull() {
        if (count < buffer.length) {
            return;
        }
        Object[] bigger = new Object[buffer.length * 2];
        for (int i = 0; i < count; i++) {
            bigger[i] = buffer[(head + i) % buffer.length];
        }
        buffer = bigger;
        head = 0;
    }

    private void requireNonEmpty() {
        if (count == 0) {
            throw new NoSuchElementException("deque is empty");
        }
    }
}
