package datastructures.queue;

import java.util.NoSuchElementException;

/**
 * A first-in, first-out queue backed by a circular buffer (ring buffer).
 *
 * <p>A naive array queue that removes from index 0 shifts every element on each dequeue
 * (O(n)). A circular buffer instead moves a {@code head} index forward and lets the tail wrap
 * around to the start of the array, so both ends are O(1).
 *
 * <p>Invariants:
 * <ul>
 *   <li>The front element is {@code buffer[head]}; the i-th element is
 *       {@code buffer[(head + i) % buffer.length]} for {@code 0 <= i < count}.</li>
 *   <li>The next free slot is {@code (head + count) % buffer.length}.</li>
 *   <li>Slots not holding an element are {@code null}.</li>
 * </ul>
 *
 * <p>Growing is the subtle part: when the elements wrap past the end of the array, copying
 * the array as-is would put them out of order. {@link #grow()} "unrolls" them into the new
 * array starting at index 0, oldest first, and resets {@code head} to 0.
 *
 * <p>Complexity: enqueue amortised O(1); dequeue, peek, size, isEmpty O(1). Space O(n).
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class CircularQueue<T> {

    private static final int INITIAL_CAPACITY = 4;

    private Object[] buffer = new Object[INITIAL_CAPACITY];
    private int head;
    private int count;

    /** Creates an empty queue. */
    public CircularQueue() {
    }

    /**
     * Adds {@code value} at the back. Amortised O(1).
     *
     * @param value the element to add
     */
    public void enqueue(T value) {
        if (count == buffer.length) {
            grow();
        }
        buffer[(head + count) % buffer.length] = value;
        count++;
    }

    /**
     * Removes and returns the front element. O(1).
     *
     * @return the oldest element
     * @throws NoSuchElementException if the queue is empty
     */
    public T dequeue() {
        T front = peek();
        buffer[head] = null;
        head = (head + 1) % buffer.length; // wrap around instead of shifting
        count--;
        return front;
    }

    /**
     * Returns the front element without removing it. O(1).
     *
     * @return the oldest element
     * @throws NoSuchElementException if the queue is empty
     */
    @SuppressWarnings("unchecked") // only T values are ever stored
    public T peek() {
        if (count == 0) {
            throw new NoSuchElementException("queue is empty");
        }
        return (T) buffer[head];
    }

    /**
     * Number of elements.
     *
     * @return the size
     */
    public int size() {
        return count;
    }

    /**
     * Whether the queue has no elements.
     *
     * @return {@code true} if empty
     */
    public boolean isEmpty() {
        return count == 0;
    }

    /**
     * Length of the backing buffer. Exposed so tests can observe growth.
     *
     * @return the capacity
     */
    public int capacity() {
        return buffer.length;
    }

    /** Doubles the buffer and copies the elements front-to-back into slots 0..count-1. */
    private void grow() {
        Object[] bigger = new Object[buffer.length * 2];
        for (int i = 0; i < count; i++) {
            bigger[i] = buffer[(head + i) % buffer.length];
        }
        buffer = bigger;
        head = 0;
    }
}
