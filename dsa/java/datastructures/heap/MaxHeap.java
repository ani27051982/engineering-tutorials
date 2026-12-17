package datastructures.heap;

import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * A binary max-heap: {@link #pop()} always returns the largest element.
 *
 * <p>Stored as an array where the children of index {@code i} are at {@code 2i + 1} and
 * {@code 2i + 2}. Invariant: {@code parent >= child} for every edge, so the largest element is at the root.
 * The heap is only partially ordered (siblings are in no particular order), which is exactly why
 * push and pop cost O(log n) instead of the O(n) of keeping a sorted list.
 *
 * <p>Complexity: push, pop O(log n); peek, size, isEmpty O(1); heapify O(n); drain O(n log n).
 * Space O(n). See {@link MinHeap} for the mirror image and {@link StablePriorityQueue} for
 * (priority, value) pairs.
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class MaxHeap<T extends Comparable<? super T>> {

    private final BinaryHeap<T> heap = new BinaryHeap<>(Comparator.reverseOrder());

    /** Creates an empty heap. */
    public MaxHeap() {
    }

    /**
     * Adds {@code value}: append as the last leaf, then sift up while it beats its parent.
     * O(log n).
     *
     * @param value the element to add
     */
    public void push(T value) {
        heap.push(value);
    }

    /**
     * Removes and returns the largest element: the last leaf replaces the root and sifts down,
     * always swapping with the largest child. O(log n).
     *
     * @return the largest element
     * @throws NoSuchElementException if the heap is empty
     */
    public T pop() {
        return heap.pop();
    }

    /**
     * Returns the largest element without removing it. O(1).
     *
     * @return the largest element
     * @throws NoSuchElementException if the heap is empty
     */
    public T peek() {
        return heap.peek();
    }

    /**
     * REPLACES the contents with {@code values}, built bottom-up in O(n): sift down every
     * internal node from index {@code n/2 - 1} back to the root.
     *
     * @param values the new contents, in any order
     */
    public void heapify(List<? extends T> values) {
        heap.heapify(values);
    }

    /**
     * Pops every element; the result is sorted largest first and the heap is empty afterwards.
     * O(n log n). An empty heap gives an empty list.
     *
     * @return the elements in pop order
     */
    public List<T> drain() {
        return heap.drain();
    }

    /**
     * Number of elements. O(1).
     *
     * @return the size
     */
    public int size() {
        return heap.size();
    }

    /**
     * Whether the heap has no elements. O(1).
     *
     * @return {@code true} if empty
     */
    public boolean isEmpty() {
        return heap.size() == 0;
    }
}
