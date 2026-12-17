package unit.datastructures.balancedtree;

import datastructures.balancedtree.RedBlackTree;
import datastructures.balancedtree.RedBlackTree.Color;
import datastructures.balancedtree.RedBlackTree.ColoredValue;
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
 * Unit tests for {@link RedBlackTree}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RedBlackTreeTest {

    /** The red-black height bound: h <= 2 log2(n + 1). */
    private static void assertHeightBound(RedBlackTree<Integer> t) {
        double bound = 2 * Math.log(t.size() + 1) / Math.log(2);
        assertTrue(t.height() <= bound + 1e-9, "height " + t.height() + " for n = " + t.size());
    }

    @Test
    void emptyTree() {
        RedBlackTree<Integer> t = new RedBlackTree<>();
        assertEquals(0, t.height());
        assertEquals(0, t.blackHeight());
        assertThrows(NoSuchElementException.class, t::min);
        assertThrows(NoSuchElementException.class, t::max);
        assertFalse(t.remove(3));
        assertEquals(List.of(), t.preorderColors());
        assertTrue(t.validate());
    }

    @Test
    void singleNodeIsBlack() {
        RedBlackTree<Integer> t = new RedBlackTree<>();
        assertTrue(t.insert(5));
        assertFalse(t.insert(5));
        assertEquals(List.of(new ColoredValue<>(5, Color.BLACK)), t.preorderColors());
        assertEquals(1, t.blackHeight());
        assertEquals(5, t.min());
        assertEquals(5, t.max());
    }

    @Test
    @DisplayName("ascending inserts: case 3 rotations and case 1 recolourings")
    void ascendingInserts() {
        RedBlackTree<Integer> t = new RedBlackTree<>();
        for (int v = 1; v <= 5; v++) {
            t.insert(v);
            assertTrue(t.validate());
        }
        assertEquals(List.of(new ColoredValue<>(2, Color.BLACK), new ColoredValue<>(1, Color.BLACK),
                new ColoredValue<>(4, Color.BLACK), new ColoredValue<>(3, Color.RED),
                new ColoredValue<>(5, Color.RED)), t.preorderColors());
        assertEquals(List.of(1, 2, 3, 4, 5), t.inorder());
    }

    @Test
    @DisplayName("removing a two-child node: the successor takes over its colour")
    void removeTwoChildren() {
        RedBlackTree<Integer> t = new RedBlackTree<>();
        for (int v : new int[] {2, 1, 4, 3, 5}) {
            t.insert(v);
        }
        assertTrue(t.remove(2));
        assertEquals(3, t.preorderColors().get(0).value());
        assertEquals(Color.BLACK, t.preorderColors().get(0).color());
        assertTrue(t.validate());
        assertEquals(List.of(1, 3, 4, 5), t.inorder());
    }

    @Test
    @DisplayName("sorted input stays within 2 log2(n + 1)")
    void sortedInputStaysShallow() {
        RedBlackTree<Integer> t = new RedBlackTree<>();
        for (int v = 0; v < 10_000; v++) {
            t.insert(v);
        }
        assertHeightBound(t);
        assertTrue(t.validate());
        for (int v = 0; v < 10_000; v += 2) {
            t.remove(v);
        }
        assertHeightBound(t);
        assertTrue(t.validate());
    }

    @Test
    @DisplayName("random inserts and removes agree with TreeSet and keep every invariant")
    void matchesTreeSet() {
        Random random = new Random(1234);
        RedBlackTree<Integer> t = new RedBlackTree<>();
        TreeSet<Integer> model = new TreeSet<>();
        for (int step = 0; step < 4000; step++) {
            int v = random.nextInt(300);
            if (random.nextInt(3) > 0) {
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
        assertEquals(model.first(), t.min());
        assertEquals(model.last(), t.max());
        while (!model.isEmpty()) {
            int v = model.pollFirst();
            assertTrue(t.remove(v));
            assertTrue(t.validate());
        }
        assertEquals(0, t.size());
    }
}
