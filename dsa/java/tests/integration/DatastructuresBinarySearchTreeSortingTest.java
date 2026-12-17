package integration;

import algorithms.sorting.mergesort.MergeSort;
import algorithms.twopointers.removeduplicates.RemoveDuplicates;
import datastructures.binarysearchtree.BinarySearchTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Binary search tree + sorting + two pointers: three different routes to "the distinct values
 * in ascending order" must agree.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class DatastructuresBinarySearchTreeSortingTest {

    private static List<Integer> randomValues(Random random) {
        List<Integer> xs = new ArrayList<>();
        int n = random.nextInt(100);
        for (int i = 0; i < n; i++) {
            xs.add(random.nextInt(60) - 30);
        }
        return xs;
    }

    private static BinarySearchTree<Integer> treeOf(List<Integer> xs) {
        BinarySearchTree<Integer> tree = new BinarySearchTree<>();
        xs.forEach(tree::insert);
        return tree;
    }

    @Test
    @DisplayName("BST in-order traversal equals merge sort of the distinct inserted values")
    void inorderEqualsMergeSortOfDistinctValues() {
        Random random = new Random(11);
        for (int trial = 0; trial < 30; trial++) {
            List<Integer> xs = randomValues(random);
            List<Integer> distinct = new ArrayList<>(new LinkedHashSet<>(xs));
            BinarySearchTree<Integer> tree = treeOf(xs);
            assertEquals(MergeSort.mergeSort(distinct), tree.inorder());
            assertEquals(distinct.size(), tree.size());
        }
    }

    @Test
    @DisplayName("removeDuplicates(mergeSort(xs)) equals BST in-order of xs")
    void dedupedSortEqualsInorder() {
        Random random = new Random(12);
        for (int trial = 0; trial < 30; trial++) {
            List<Integer> xs = randomValues(random);
            assertEquals(treeOf(xs).inorder(), RemoveDuplicates.removeDuplicates(MergeSort.mergeSort(xs)));
        }
    }

    @Test
    @DisplayName("after random removals the tree still matches the sorted remaining values")
    void removalsKeepTreeSorted() {
        Random random = new Random(13);
        List<Integer> xs = randomValues(random);
        BinarySearchTree<Integer> tree = treeOf(xs);
        List<Integer> remaining = RemoveDuplicates.removeDuplicates(MergeSort.mergeSort(xs));
        for (int i = 0; i < 40; i++) {
            int victim = random.nextInt(60) - 30;
            assertEquals(remaining.remove(Integer.valueOf(victim)), tree.remove(victim));
            assertEquals(remaining, tree.inorder());
        }
    }
}
