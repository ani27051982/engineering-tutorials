package unit.datastructures.binarysearchtree;

import datastructures.binarysearchtree.BinarySearchTree;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link BinarySearchTree}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BinarySearchTreeTest {

    //        50
    //      /    \
    //    30      70
    //   /  \    /  \
    //  20  40  60  80
    //            \
    //            65
    private BinarySearchTree<Integer> tree;

    @BeforeEach
    void buildSampleTree() {
        tree = new BinarySearchTree<>();
        for (int v : new int[] {50, 30, 70, 20, 40, 60, 80, 65}) {
            assertTrue(tree.insert(v));
        }
    }

    @Test
    void emptyTree() {
        BinarySearchTree<Integer> empty = new BinarySearchTree<>();
        assertEquals(0, empty.size());
        assertEquals(0, empty.height());
        assertEquals(List.of(), empty.inorder());
        assertFalse(empty.contains(1));
        assertFalse(empty.remove(1));
        assertThrows(NoSuchElementException.class, empty::min);
        assertThrows(NoSuchElementException.class, empty::max);
    }

    @Test
    void duplicateInsertIsRejected() {
        assertFalse(tree.insert(40));
        assertEquals(8, tree.size());
    }

    @Test
    void traversals() {
        assertEquals(List.of(20, 30, 40, 50, 60, 65, 70, 80), tree.inorder());
        assertEquals(List.of(50, 30, 20, 40, 70, 60, 65, 80), tree.preorder());
    }

    @Test
    void minMaxHeightContains() {
        assertEquals(20, tree.min());
        assertEquals(80, tree.max());
        assertEquals(4, tree.height());
        assertTrue(tree.contains(65));
        assertFalse(tree.contains(66));
    }

    @Test
    void removeLeaf() {
        assertTrue(tree.remove(20));
        assertEquals(List.of(50, 30, 40, 70, 60, 65, 80), tree.preorder());
    }

    @Test
    @DisplayName("removing a node with one child splices the child into its place")
    void removeNodeWithOneChild() {
        assertTrue(tree.remove(60)); // 60 has only the right child 65
        assertEquals(List.of(50, 30, 20, 40, 70, 65, 80), tree.preorder());
    }

    @Test
    @DisplayName("removing a node with two children copies the in-order successor")
    void removeNodeWithTwoChildren() {
        assertTrue(tree.remove(70)); // successor of 70 is 80
        assertEquals(List.of(50, 30, 20, 40, 80, 60, 65), tree.preorder());
        assertEquals(7, tree.size());
    }

    @Test
    void removeMissingValue() {
        assertFalse(tree.remove(99));
        assertEquals(8, tree.size());
    }

    @Test
    void worksWithStrings() {
        BinarySearchTree<String> words = new BinarySearchTree<>();
        for (String w : new String[] {"m", "c", "x", "a"}) {
            words.insert(w);
        }
        assertEquals(List.of("a", "c", "m", "x"), words.inorder());
    }

    @Test
    void nullIsRejected() {
        assertThrows(NullPointerException.class, () -> tree.insert(null));
    }
}
