package datastructures.heap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * The array-backed binary heap shared by {@link MinHeap}, {@link MaxHeap} and
 * {@link StablePriorityQueue}; package-private because the order is fixed by those wrappers.
 *
 * <p>The tree is stored level by level in a list: the children of index {@code i} are at
 * {@code 2i + 1} and {@code 2i + 2}, its parent at {@code (i - 1) / 2}. No pointers, no gaps:
 * a complete binary tree fits an array exactly.
 *
 * <p>Heap invariant: for every {@code i > 0}, {@code order.compare(parent(i), i) <= 0}, so the
 * element that comes "first" in {@code order} is at index 0.
 *
 * <p>Complexity: push and pop O(log n) (one root-to-leaf path), peek and size O(1), heapify
 * O(n) (bottom-up), drain O(n log n). Space O(n).
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
final class BinaryHeap<T> {

    private final Comparator<? super T> order;
    private final List<T> items = new ArrayList<>();

    /**
     * Creates an empty heap.
     *
     * @param order the element that compares smallest is popped first
     */
    BinaryHeap(Comparator<? super T> order) {
        this.order = order;
    }

    /** Appends at the end (the next free leaf) and sifts up. O(log n). */
    void push(T value) {
        items.add(value);
        siftUp(items.size() - 1);
    }

    /**
     * Moves the last leaf to the root and sifts it down. When the heap holds one element there
     * is nothing to move: removing the last element IS the pop (a stale root must not be
     * sifted). O(log n).
     */
    T pop() {
        T top = peek();
        T last = items.remove(items.size() - 1);
        if (!items.isEmpty()) {
            items.set(0, last);
            siftDown(0);
        }
        return top;
    }

    /** The first element in {@code order}. O(1). */
    T peek() {
        if (items.isEmpty()) {
            throw new NoSuchElementException("heap is empty");
        }
        return items.get(0);
    }

    /**
     * Replaces the contents with {@code values}, built bottom-up: leaves (the second half) are
     * already heaps, so sift down every internal node from the last one ({@code n/2 - 1}) to the
     * root. Most nodes are near the bottom and sift only a few levels, which sums to O(n),
     * cheaper than n pushes (O(n log n)).
     */
    void heapify(List<? extends T> values) {
        items.clear();
        items.addAll(values);
        for (int i = items.size() / 2 - 1; i >= 0; i--) {
            siftDown(i);
        }
    }

    /** Pops everything, in pop order. O(n log n). */
    List<T> drain() {
        List<T> out = new ArrayList<>(items.size());
        while (!items.isEmpty()) {
            out.add(pop());
        }
        return out;
    }

    int size() {
        return items.size();
    }

    private void siftUp(int i) {
        while (i > 0) {
            int parent = (i - 1) / 2;
            if (order.compare(items.get(i), items.get(parent)) >= 0) {
                return; // parent already comes first: invariant restored
            }
            swap(i, parent);
            i = parent;
        }
    }

    private void siftDown(int i) {
        int n = items.size();
        while (true) {
            int left = 2 * i + 1;
            int right = left + 1;
            // Swap with the child that comes FIRST; swapping with the other one would put it
            // above its sibling, which may come before it, breaking the invariant.
            int best = i;
            if (left < n && order.compare(items.get(left), items.get(best)) < 0) {
                best = left;
            }
            if (right < n && order.compare(items.get(right), items.get(best)) < 0) {
                best = right;
            }
            if (best == i) {
                return;
            }
            swap(i, best);
            i = best;
        }
    }

    private void swap(int a, int b) {
        T tmp = items.get(a);
        items.set(a, items.get(b));
        items.set(b, tmp);
    }
}
