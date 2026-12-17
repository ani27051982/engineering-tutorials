package unit.datastructures.binarytree;

import datastructures.binarytree.BinaryTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link BinaryTree}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BinaryTreeTest {

    //        1
    //      /   \
    //     2     3
    //    / \     \
    //   4   5     6
    //      /
    //     7
    private static final List<Integer> SAMPLE = Arrays.asList(1, 2, 3, 4, 5, null, 6, null, null, 7);

    @Test
    void emptyTree() {
        for (List<Integer> input : List.of(List.<Integer>of(), Arrays.<Integer>asList((Integer) null),
                Arrays.<Integer>asList(null, null))) {
            BinaryTree<Integer> t = new BinaryTree<>(input);
            assertEquals(0, t.size());
            assertEquals(0, t.height());
            assertEquals(List.of(), t.preorder());
            assertEquals(List.of(), t.inorderIterative());
            assertEquals(List.of(), t.postorderIterative());
            assertEquals(List.of(), t.levelOrder());
            assertEquals(List.of(), t.toLevelOrder());
            t.mirror();
            assertThrows(NoSuchElementException.class, () -> t.lca(1, 1));
        }
    }

    @Test
    @DisplayName("values without a parent are rejected")
    void invalidLevelOrder() {
        assertThrows(IllegalArgumentException.class, () -> new BinaryTree<>(Arrays.asList(null, 1)));
        assertThrows(IllegalArgumentException.class, () -> new BinaryTree<>(Arrays.asList(1, null, null, 5)));
        assertThrows(IllegalArgumentException.class, () -> new BinaryTree<>(Arrays.asList(1, 2, null, null, null, 3)));
        assertEquals(List.of(1), new BinaryTree<>(Arrays.asList(1, null, null, null)).toLevelOrder());
    }

    @Test
    void traversals() {
        BinaryTree<Integer> t = new BinaryTree<>(SAMPLE);
        assertEquals(7, t.size());
        assertEquals(4, t.height());
        assertEquals(List.of(1, 2, 4, 5, 7, 3, 6), t.preorder());
        assertEquals(List.of(4, 2, 7, 5, 1, 3, 6), t.inorder());
        assertEquals(List.of(4, 7, 5, 2, 6, 3, 1), t.postorder());
        assertEquals(t.preorder(), t.preorderIterative());
        assertEquals(t.inorder(), t.inorderIterative());
        assertEquals(t.postorder(), t.postorderIterative());
        assertEquals(List.of(List.of(1), List.of(2, 3), List.of(4, 5, 6), List.of(7)), t.levelOrder());
        assertEquals(SAMPLE, t.toLevelOrder());
    }

    @Test
    void mirror() {
        BinaryTree<Integer> t = new BinaryTree<>(SAMPLE);
        List<Integer> inorder = t.inorder();
        t.mirror();
        Collections.reverse(inorder);
        assertEquals(inorder, t.inorder());
        assertEquals(Arrays.asList(1, 3, 2, 6, null, 5, 4, null, null, null, 7), t.toLevelOrder());
        t.mirror();
        assertEquals(SAMPLE, t.toLevelOrder());
    }

    @Test
    void lowestCommonAncestor() {
        BinaryTree<Integer> t = new BinaryTree<>(SAMPLE);
        assertEquals(2, t.lca(4, 7));
        assertEquals(1, t.lca(7, 6));
        assertEquals(5, t.lca(5, 7)); // a node is its own ancestor
        assertEquals(3, t.lca(3, 3));
        assertEquals(1, t.lca(1, 4));
        assertThrows(NoSuchElementException.class, () -> t.lca(4, 8));
    }

    @Test
    void duplicateValuesUseFirstPreorderOccurrence() {
        BinaryTree<Integer> t = new BinaryTree<>(Arrays.asList(1, 2, 2, 3));
        assertEquals(2, t.lca(3, 2)); // the 2 met first in preorder is 3's parent
    }

    @Test
    @DisplayName("iterative traversals and round trips on random trees")
    void randomTrees() {
        Random random = new Random(17);
        for (int round = 0; round < 200; round++) {
            List<Integer> levels = new ArrayList<>();
            levels.add(0);
            int waiting = 1;
            int next = 1;
            while (waiting > 0 && levels.size() < 40) {
                waiting--;
                for (int side = 0; side < 2; side++) {
                    if (random.nextInt(3) > 0) {
                        levels.add(next++);
                        waiting++;
                    } else {
                        levels.add(null);
                    }
                }
            }
            while (levels.get(levels.size() - 1) == null) {
                levels.remove(levels.size() - 1);
            }
            BinaryTree<Integer> t = new BinaryTree<>(levels);
            assertEquals(levels, t.toLevelOrder());
            assertEquals(t.preorder(), t.preorderIterative());
            assertEquals(t.inorder(), t.inorderIterative());
            assertEquals(t.postorder(), t.postorderIterative());
            assertEquals(t.size(), t.levelOrder().stream().mapToInt(List::size).sum());
            assertEquals(t.height(), t.levelOrder().size());
        }
    }
}
