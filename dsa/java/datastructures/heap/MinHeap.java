package datastructures.heap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * A binary min-heap: {@link #pop()} always returns the smallest element.
 *
 * <p>Stored as an array where the children of index {@code i} are at {@code 2i + 1} and
 * {@code 2i + 2}. Invariant: {@code parent <= child} for every edge, so the smallest element is at the root.
 * The heap is only partially ordered (siblings are in no particular order), which is exactly why
 * push and pop cost O(log n) instead of the O(n) of keeping a sorted list.
 *
 * <p>Complexity: push, pop O(log n); peek, size, isEmpty O(1); heapify O(n); drain O(n log n).
 * Space O(n). See {@link MaxHeap} for the mirror image and {@link StablePriorityQueue} for
 * (priority, value) pairs.
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class MinHeap<T extends Comparable<? super T>> {

    private final BinaryHeap<T> heap = new BinaryHeap<>(Comparator.naturalOrder());

    /** Creates an empty heap. */
    public MinHeap() {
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
     * Removes and returns the smallest element: the last leaf replaces the root and sifts down,
     * always swapping with the smallest child. O(log n).
     *
     * @return the smallest element
     * @throws NoSuchElementException if the heap is empty
     */
    public T pop() {
        return heap.pop();
    }

    /**
     * Returns the smallest element without removing it. O(1).
     *
     * @return the smallest element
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
     * Pops every element; the result is sorted smallest first and the heap is empty afterwards.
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

    /**
     * Demo of the heap lesson: a min-heap and a max-heap built with pushes and with the O(n)
     * bottom-up heapify, and the stable priority queue that breaks priority ties first in, first
     * out. Ends with an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.heap.MinHeap}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Min-heap ==");
        MinHeap<Integer> min = new MinHeap<>();
        for (int v : new int[] {5, 3, 8, 1}) {
            min.push(v);
        }
        System.out.println("push 5, 3, 8, 1 -> peek " + min.peek() + ", size " + min.size());
        System.out.println("pop -> " + min.pop() + ", then pop -> " + min.pop());
        min.push(0);
        // drain pops until empty, so it returns the remaining values in ascending order.
        System.out.println("push 0, drain -> " + min.drain() + ", isEmpty " + min.isEmpty());
        min.heapify(List.of(9, 4, 7, 1, 2));
        System.out.println("heapify [9, 4, 7, 1, 2] -> peek " + min.peek() + ", drain " + min.drain());

        System.out.println("== Max-heap ==");
        MaxHeap<Integer> max = new MaxHeap<>();
        max.heapify(List.of(9, 4, 7, 1, 2));
        System.out.println("heapify [9, 4, 7, 1, 2] -> pop " + max.pop() + ", peek " + max.peek());
        max.push(10);
        System.out.println("push 10 -> drain " + max.drain() + " (descending)");

        System.out.println("== Stable priority queue ==");
        StablePriorityQueue<String> jobs = new StablePriorityQueue<>();
        jobs.push(2, "email");
        jobs.push(1, "deploy");
        jobs.push(2, "report");
        jobs.push(1, "rollback");
        System.out.println("push (2, email), (1, deploy), (2, report), (1, rollback)");
        System.out.println("peek -> " + jobs.peek().value() + " (lowest priority number first)");
        // Equal priorities come out in insertion order: the heap alone would not guarantee that.
        List<String> order = new ArrayList<>();
        for (StablePriorityQueue.Item<String> item : jobs.drain()) {
            order.add(item.priority() + ":" + item.value());
        }
        System.out.println("drain -> " + order);
        // Edge case: duplicates are kept, not merged.
        MinHeap<Integer> dups = new MinHeap<>();
        dups.heapify(List.of(3, 3, 3));
        System.out.println("heapify [3, 3, 3] -> drain " + dups.drain());
        try {
            min.pop();
        } catch (NoSuchElementException e) {
            System.out.println("pop() on an empty heap -> error: " + e.getMessage());
        }
    }
}
