package regression;

import algorithms.searching.Searching;
import algorithms.sorting.Sorting;
import algorithms.dynamicprogramming.DynamicProgramming;
import datastructures.array.DynamicArray;
import datastructures.binarysearchtree.BinarySearchTree;
import datastructures.linkedlist.SinglyLinkedList;
import datastructures.queue.CircularQueue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Named tests for bugs that are easy to reintroduce. Each method name says which bug it
 * guards against; the Javadoc says what the broken version did.
 */
@Tag("regression")
class NamedBugRegressionTest {

    /**
     * A first-element pivot with recursion on both sides recurses n deep on sorted input and
     * throws StackOverflowError (and takes O(n^2) time). Median-of-three plus "recurse on the
     * smaller side" keeps it fast and shallow.
     */
    @Test
    @Timeout(10)
    @DisplayName("quick sort on 100,000 sorted, reversed and equal elements does not overflow the stack")
    void quickSortOnLargeSortedInputDoesNotOverflowStack() {
        List<Integer> sorted = IntStream.range(0, 100_000).boxed().toList();
        List<Integer> reversed = new ArrayList<>(sorted);
        Collections.reverse(reversed);
        List<Integer> equal = Collections.nCopies(100_000, 7);
        assertEquals(sorted, Sorting.quickSort(sorted));
        assertEquals(sorted, Sorting.quickSort(reversed));
        assertEquals(equal, Sorting.quickSort(equal));
        assertEquals(sorted.subList(0, 10_000), Sorting.quickSort(sorted.subList(0, 10_000)));
    }

    /**
     * A sort that works in place on the caller's list silently reorders the caller's data.
     */
    @Test
    void sortsReturnNewListsAndNeverMutateInput() {
        List<Integer> input = new ArrayList<>(List.of(3, 1, 2));
        Sorting.insertionSort(input);
        Sorting.mergeSort(input);
        Sorting.quickSort(input);
        Sorting.heapSort(input);
        assertEquals(List.of(3, 1, 2), input);
    }

    /**
     * Growing a wrapped circular buffer with a plain Arrays.copyOf keeps the physical layout,
     * so dequeue returns elements out of order. grow() must unroll from head.
     */
    @Test
    void queueWrapThenGrowKeepsFifoOrder() {
        CircularQueue<Integer> q = new CircularQueue<>();
        List<Integer> expected = new ArrayList<>();
        int next = 0;
        // Interleave so the head keeps moving and growth happens at different offsets.
        for (int round = 0; round < 50; round++) {
            for (int i = 0; i < 3; i++) {
                q.enqueue(next);
                expected.add(next++);
            }
            int oldest = expected.remove(0);
            assertEquals(oldest, q.dequeue());
        }
        List<Integer> drained = new ArrayList<>();
        while (!q.isEmpty()) {
            drained.add(q.dequeue());
        }
        assertEquals(expected, drained);
    }

    /**
     * Removing a two-child root by splicing in its left child (instead of the in-order
     * successor) breaks the BST property, so later contains() calls miss values.
     */
    @Test
    void bstRemoveRootWithTwoChildrenUsesInorderSuccessor() {
        BinarySearchTree<Integer> t = new BinarySearchTree<>();
        for (int v : new int[] {50, 30, 70, 60, 80, 65}) {
            t.insert(v);
        }
        assertTrue(t.remove(50));
        assertEquals(List.of(60, 30, 70, 65, 80), t.preorder());
        assertEquals(List.of(30, 60, 65, 70, 80), t.inorder());
        for (int v : new int[] {30, 60, 65, 70, 80}) {
            assertTrue(t.contains(v), "lost " + v);
        }
        assertEquals(5, t.size());
    }

    /**
     * popBack/popFront that empty the list but forget to clear the tail leave a dangling tail,
     * so the next pushBack links onto a detached node and the element disappears.
     */
    @Test
    void linkedListPopToEmptyResetsTail() {
        SinglyLinkedList<Integer> l = new SinglyLinkedList<>();
        l.pushBack(1);
        l.pushBack(2);
        l.popBack();
        l.popBack();
        l.pushBack(3);
        assertEquals(List.of(3), l.toList());
        l.popFront();
        l.pushBack(4);
        assertEquals(List.of(4), l.toList());
    }

    /**
     * Growing after the bounds check fails would bump the capacity on a rejected insert; growing
     * only in push (not insert) would overflow the backing array when inserting into a full
     * array.
     */
    @Test
    void dynamicArrayInsertIntoFullArrayGrowsAndRejectedInsertDoesNot() {
        DynamicArray<Integer> a = new DynamicArray<>();
        for (int i = 0; i < 4; i++) {
            a.push(i);
        }
        try {
            a.insert(9, 9);
        } catch (IndexOutOfBoundsException expected) {
            // expected
        }
        assertEquals(4, a.capacity());
        a.insert(2, 99);
        assertEquals(8, a.capacity());
        assertEquals(List.of(0, 1, 99, 2, 3), a.toList());
    }

    /**
     * Computing Fibonacci with doubles loses precision above 2^53; F(70) and beyond must be
     * exact.
     */
    @Test
    void fibonacciSeventyIsExact() {
        assertEquals(190_392_490_709_135L, DynamicProgramming.fibonacciBottomUp(70));
        assertEquals(190_392_490_709_135L, DynamicProgramming.fibonacciMemo(70));
    }

    /**
     * A binary search that returns the first match it hits (not the leftmost) gives an
     * arbitrary index among duplicates.
     */
    @Test
    void binarySearchReturnsLeftmostAmongManyDuplicates() {
        List<Integer> data = new ArrayList<>(Collections.nCopies(1_000, 5));
        data.add(0, 1);
        assertEquals(1, Searching.binarySearch(data, 5));
    }
}
