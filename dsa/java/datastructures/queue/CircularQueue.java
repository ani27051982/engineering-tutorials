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

    /**
     * Demo of the queue lesson: a FIFO ring buffer whose head wraps around and which unrolls
     * into a bigger buffer when full, and the double-ended variant. Ends with an edge case and a
     * caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.queue.CircularQueue}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Circular queue ==");
        CircularQueue<String> q = new CircularQueue<>();
        q.enqueue("a");
        q.enqueue("b");
        q.enqueue("c");
        System.out.println("enqueue a, b, c -> size " + q.size() + ", capacity " + q.capacity() + ", peek " + q.peek());
        System.out.println("dequeue -> " + q.dequeue() + ", dequeue -> " + q.dequeue());
        // The tail wraps to the start of the buffer: slots freed by dequeue are reused, no shifting.
        q.enqueue("d");
        q.enqueue("e");
        q.enqueue("f");
        System.out.println("enqueue d, e, f (wraps around) -> size " + q.size() + ", capacity " + q.capacity());
        q.enqueue("g");
        System.out.println("enqueue g (full, grows) -> size " + q.size() + ", capacity " + q.capacity());
        StringBuilder out = new StringBuilder();
        while (!q.isEmpty()) {
            out.append(q.dequeue());
        }
        System.out.println("dequeue all -> " + out + " (FIFO order survived the wrap and the resize)");
        try {
            q.dequeue();
        } catch (NoSuchElementException e) {
            System.out.println("dequeue() on an empty queue -> error: " + e.getMessage());
        }

        System.out.println("== Circular deque ==");
        CircularDeque<Integer> d = new CircularDeque<>();
        d.pushBack(2);
        d.pushFront(1);
        d.pushBack(3);
        d.pushFront(0);
        System.out.println("pushBack 2, pushFront 1, pushBack 3, pushFront 0 -> " + d.toList() + " (capacity " + d.capacity() + ")");
        System.out.println("get(1) -> " + d.get(1) + ", peekFront " + d.peekFront() + ", peekBack " + d.peekBack());
        d.pushBack(4);
        System.out.println("pushBack 4 (grows) -> " + d.toList() + " (capacity " + d.capacity() + ")");
        System.out.println("popBack -> " + d.popBack() + ", popFront -> " + d.popFront() + ", now " + d.toList());
        // Edge case: a deque used from one end only is a stack.
        CircularDeque<Integer> stack = new CircularDeque<>();
        stack.pushBack(1);
        stack.pushBack(2);
        System.out.println("pushBack 1, 2 then popBack -> " + stack.popBack() + " (LIFO from one end)");
        try {
            d.get(7);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("get(7) -> error: " + e.getMessage());
        }
    }
}
