package integration;

import datastructures.balancedtree.AvlTree;
import datastructures.balancedtree.RedBlackTree;
import datastructures.binarysearchtree.BinarySearchTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AVL and red-black trees store the same set as the plain BST lesson: same answers to every
 * insert/remove/contains, same in-order, same min and max; only the shapes (heights) differ.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class DatastructuresBalancedTreesBstTest {

    @Test
    @DisplayName("AVL and red-black agree with the BST on random operations")
    void sameSetAsBinarySearchTree() {
        Random random = new Random(31);
        BinarySearchTree<Integer> bst = new BinarySearchTree<>();
        AvlTree<Integer> avl = new AvlTree<>();
        RedBlackTree<Integer> rb = new RedBlackTree<>();
        for (int step = 0; step < 3000; step++) {
            int v = random.nextInt(500);
            if (random.nextInt(3) > 0) {
                boolean added = bst.insert(v);
                assertEquals(added, avl.insert(v));
                assertEquals(added, rb.insert(v));
            } else {
                boolean removed = bst.remove(v);
                assertEquals(removed, avl.remove(v));
                assertEquals(removed, rb.remove(v));
            }
            assertEquals(bst.contains(step % 500), avl.contains(step % 500));
            assertEquals(bst.contains(step % 500), rb.contains(step % 500));
        }
        assertEquals(bst.inorder(), avl.inorder());
        assertEquals(bst.inorder(), rb.inorder());
        assertEquals(bst.size(), avl.size());
        assertEquals(bst.size(), rb.size());
        assertEquals(bst.min(), avl.min());
        assertEquals(bst.max(), rb.max());
        assertTrue(avl.validate());
        assertTrue(rb.validate());
    }

    @Test
    @DisplayName("on sorted input the BST degenerates while both balanced trees stay logarithmic")
    void sortedInputHeights() {
        BinarySearchTree<Integer> bst = new BinarySearchTree<>();
        AvlTree<Integer> avl = new AvlTree<>();
        RedBlackTree<Integer> rb = new RedBlackTree<>();
        for (int v = 0; v < 1000; v++) {
            bst.insert(v);
            avl.insert(v);
            rb.insert(v);
        }
        assertEquals(1000, bst.height());
        assertTrue(avl.height() <= 15, "avl " + avl.height());
        assertTrue(rb.height() <= 20, "red-black " + rb.height());
        assertEquals(bst.inorder(), avl.inorder());
        assertEquals(bst.inorder(), rb.inorder());
    }
}
