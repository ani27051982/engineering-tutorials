package regression.datastructures;

import datastructures.balancedtree.AvlTree;
import datastructures.balancedtree.RedBlackTree;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Named regression tests for the AVL and red-black trees.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BalancedTreeNamedBugsTest {

    /**
     * After a removal the heavy child can be perfectly balanced. Treating balance 0 like a
     * zig-zag (double rotation) leaves the tree unbalanced; it needs one single rotation.
     */
    @Test
    void avlRemoveWithBalancedChildUsesSingleRotation() {
        AvlTree<Integer> t = new AvlTree<>();
        for (int v : new int[] {2, 1, 4, 3, 5}) {
            t.insert(v);
        }
        assertTrue(t.remove(1));
        assertEquals(List.of(4, 2, 3, 5), t.preorder());
        assertTrue(t.validate());
    }

    /**
     * A rotation that updated the new subtree root before the node that moved below it cached a
     * height computed from a stale child: validate() caught the wrong heights.
     */
    @Test
    void avlHeightUpdatedAfterRotationBottomUp() {
        AvlTree<Integer> t = new AvlTree<>();
        for (int v = 1; v <= 7; v++) {
            t.insert(v); // ascending inserts: a left rotation at every other step
            assertTrue(t.validate(), "after inserting " + v);
        }
        assertEquals(3, t.height());
        assertEquals(List.of(4, 2, 1, 3, 6, 5, 7), t.preorder());
    }

    /**
     * Deleting a black leaf leaves x = nil; with a plain null instead of the CLRS sentinel the
     * fix-up cannot reach x's parent and sibling (NullPointerException or a skipped fix-up).
     */
    @Test
    void rbDeleteFixupHandlesNilXWithParent() {
        RedBlackTree<Integer> t = new RedBlackTree<>();
        for (int v : new int[] {10, 5, 15, 3, 7, 12, 20}) {
            t.insert(v);
        }
        for (int v : new int[] {3, 7, 12, 20}) {
            t.remove(v); // red leaves: no fix-up yet, leaves 10, 5, 15 all black
        }
        assertTrue(t.remove(5)); // black leaf: x is nil, sibling 15 found through x.parent
        assertTrue(t.validate());
        assertEquals(List.of(List.of(10, "B"), List.of(15, "R")),
                t.preorderColors().stream().map(cv -> List.<Object>of(cv.value(), cv.color().symbol())).toList());
    }

    /** Insert case 1 can recolour the root red; the fix-up must end with root.color = BLACK. */
    @Test
    void rbRootIsRecolouredBlackAfterInsertFixup() {
        RedBlackTree<Integer> t = new RedBlackTree<>();
        for (int v : new int[] {2, 1, 3, 4}) { // 4: uncle 1 is red, recolouring reaches the root
            t.insert(v);
        }
        assertEquals(RedBlackTree.Color.BLACK, t.preorderColors().get(0).color());
        assertEquals(2, t.blackHeight());
        assertTrue(t.validate());
    }
}
