package unit.datastructures.balancedtree;

import datastructures.balancedtree.AvlTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link AvlTree}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AvlTreeTest {

    /** The AVL height bound: h < 1.4405 log2(n + 2) - 0.3277. */
    private static void assertHeightBound(AvlTree<Integer> t) {
        double bound = 1.4405 * (Math.log(t.size() + 2) / Math.log(2)) - 0.3277;
        assertTrue(t.height() < bound, "height " + t.height() + " for n = " + t.size());
    }

    @Test
    void emptyTree() {
        AvlTree<Integer> t = new AvlTree<>();
        assertEquals(0, t.height());
        assertEquals(0, t.size());
        assertThrows(NoSuchElementException.class, t::min);
        assertThrows(NoSuchElementException.class, t::max);
        assertFalse(t.remove(1));
        assertFalse(t.contains(1));
        assertTrue(t.validate());
    }

    @Test
    @DisplayName("the four rotation cases on insert")
    void insertRotations() {
        int[][] orders = {{3, 2, 1}, {1, 2, 3}, {3, 1, 2}, {1, 3, 2}}; // LL, RR, LR, RL
        for (int[] order : orders) {
            AvlTree<Integer> t = new AvlTree<>();
            for (int v : order) {
                assertTrue(t.insert(v));
            }
            assertEquals(List.of(2, 1, 3), t.preorder());
            assertEquals(2, t.height());
            assertTrue(t.validate());
        }
    }

    @Test
    void duplicatesAndQueries() {
        AvlTree<Integer> t = new AvlTree<>();
        for (int v : new int[] {50, 20, 80, 10, 30}) {
            t.insert(v);
        }
        assertFalse(t.insert(20));
        assertEquals(5, t.size());
        assertEquals(10, t.min());
        assertEquals(80, t.max());
        assertTrue(t.contains(30));
        assertFalse(t.contains(31));
        assertEquals(List.of(10, 20, 30, 50, 80), t.inorder());
    }

    @Test
    @DisplayName("removing a node with two children uses the in-order successor")
    void removeTwoChildren() {
        AvlTree<Integer> t = new AvlTree<>();
        for (int v : new int[] {4, 2, 6, 1, 3, 5, 7}) {
            t.insert(v);
        }
        assertTrue(t.remove(4));
        assertEquals(List.of(5, 2, 1, 3, 6, 7), t.preorder());
        assertTrue(t.validate());
        assertFalse(t.remove(4));
    }

    @Test
    @DisplayName("sorted input stays logarithmic (an unbalanced BST would have height n)")
    void sortedInputStaysShallow() {
        AvlTree<Integer> t = new AvlTree<>();
        for (int v = 0; v < 10_000; v++) {
            t.insert(v);
        }
        assertHeightBound(t);
        assertTrue(t.validate());
    }

    @Test
    @DisplayName("random inserts and removes agree with TreeSet and keep every invariant")
    void matchesTreeSet() {
        Random random = new Random(99);
        AvlTree<Integer> t = new AvlTree<>();
        TreeSet<Integer> model = new TreeSet<>();
        for (int step = 0; step < 4000; step++) {
            int v = random.nextInt(300);
            if (random.nextBoolean()) {
                assertEquals(model.add(v), t.insert(v));
            } else {
                assertEquals(model.remove(v), t.remove(v));
            }
            if (step % 50 == 0) {
                assertTrue(t.validate());
                assertHeightBound(t);
            }
        }
        assertEquals(new ArrayList<>(model), t.inorder());
        assertEquals(model.size(), t.size());
        assertTrue(t.validate());
    }
}
