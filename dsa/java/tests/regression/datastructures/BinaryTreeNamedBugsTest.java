package regression.datastructures;

import datastructures.binarytree.BinaryTree;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Named regression tests for {@link BinaryTree}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BinaryTreeNamedBugsTest {

    /**
     * A builder that used heap indices (children of i at 2i+1, 2i+2) gave null slots children,
     * so in {@code [1, null, 2, 3]} the 3 landed under the missing left child instead of under 2.
     */
    @Test
    void binaryTreeNullNodesDoNotTakeChildren() {
        BinaryTree<Integer> t = new BinaryTree<>(Arrays.asList(1, null, 2, 3));
        assertEquals(List.of(List.of(1), List.of(2), List.of(3)), t.levelOrder());
        assertEquals(List.of(1, 3, 2), t.inorder());
        assertEquals(Arrays.asList(1, null, 2, 3), t.toLevelOrder());
    }

    /** Emitting a node as soon as its left subtree was done put parents before right subtrees. */
    @Test
    void postorderIterativeVisitsRightSubtreeBeforeParent() {
        BinaryTree<Integer> t = new BinaryTree<>(Arrays.asList(1, 2, 3, 4, 5, null, 6, null, null, 7));
        assertEquals(List.of(4, 7, 5, 2, 6, 3, 1), t.postorderIterative());
        assertEquals(t.postorder(), t.postorderIterative());
    }

    /** The one-pass recursive LCA returns the one value it found; a missing value must be an error. */
    @Test
    void lcaMissingValueIsErrorNotTheOtherNode() {
        BinaryTree<Integer> t = new BinaryTree<>(List.of(1, 2, 3, 4, 5));
        assertEquals(2, t.lca(4, 5));
        assertThrows(NoSuchElementException.class, () -> t.lca(4, 99));
        assertThrows(NoSuchElementException.class, () -> t.lca(99, 4));
    }
}
