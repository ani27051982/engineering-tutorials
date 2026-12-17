package datastructures.heap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * A min-priority queue of (priority, value) pairs that is <b>FIFO among equal priorities</b>:
 * of two entries with the same priority, the one pushed first is popped first.
 *
 * <p>A plain binary heap is not stable: sifting swaps elements past equal ones, so ten jobs with
 * the same priority come out scrambled. The fix is to make every key unique: each push gets a
 * sequence number from a per-queue counter (incremented on every push, never reset), and entries
 * are ordered by {@code (priority, sequence)}. Ties on priority are then broken by arrival order.
 * ({@link java.util.PriorityQueue} has the same instability and the same remedy.)
 *
 * <p>Complexity: push, pop O(log n); peek, size, isEmpty O(1); drain O(n log n). Space O(n).
 *
 * @param <V> value type
 *
 * @author Animesh Kumar Dubey
 */
public final class StablePriorityQueue<V> {

    /**
     * One entry as returned by {@link #pop()}, {@link #peek()} and {@link #drain()}.
     *
     * @param priority smaller is served first
     * @param value    the payload
     * @param <V>      value type
     */
    public record Item<V>(int priority, V value) {
    }

    /** What the heap stores: the item plus its tie-breaking arrival number. */
    private record Sequenced<V>(int priority, long sequence, V value) {
    }

    private final BinaryHeap<Sequenced<V>> heap = new BinaryHeap<>(
            Comparator.<Sequenced<V>>comparingInt(Sequenced::priority)
                    .thenComparingLong(Sequenced::sequence));
    private long nextSequence;

    /** Creates an empty queue. */
    public StablePriorityQueue() {
    }

    /**
     * Adds {@code value} with {@code priority}. O(log n).
     *
     * @param priority smaller is served first
     * @param value    the payload
     */
    public void push(int priority, V value) {
        heap.push(new Sequenced<>(priority, nextSequence++, value));
    }

    /**
     * Removes and returns the entry with the smallest priority; among equal priorities, the one
     * pushed first. O(log n).
     *
     * @return the entry
     * @throws NoSuchElementException if the queue is empty
     */
    public Item<V> pop() {
        return toItem(heap.pop());
    }

    /**
     * Returns the entry {@link #pop()} would return, without removing it. O(1).
     *
     * @return the entry
     * @throws NoSuchElementException if the queue is empty
     */
    public Item<V> peek() {
        return toItem(heap.peek());
    }

    /**
     * Pops every entry, in service order; the queue is empty afterwards. O(n log n).
     *
     * @return the entries in pop order
     */
    public List<Item<V>> drain() {
        List<Item<V>> out = new ArrayList<>(heap.size());
        while (heap.size() > 0) {
            out.add(pop());
        }
        return out;
    }

    /**
     * Number of entries. O(1).
     *
     * @return the size
     */
    public int size() {
        return heap.size();
    }

    /**
     * Whether the queue has no entries. O(1).
     *
     * @return {@code true} if empty
     */
    public boolean isEmpty() {
        return heap.size() == 0;
    }

    private static <V> Item<V> toItem(Sequenced<V> s) {
        return new Item<>(s.priority(), s.value());
    }
}
