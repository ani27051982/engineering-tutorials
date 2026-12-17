package unit.algorithms.graphutil;

import algorithms.graphutil.GraphGroups;
import algorithms.graphutil.GraphInput;
import algorithms.graphutil.UnionFind;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the graph support helpers added with the CORE graph lessons:
 * {@link GraphInput}, {@link GraphGroups} and {@link UnionFind}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GraphUtilCoreHelpersTest {

    @Test
    void validateAcceptsGoodInputAndRejectsBadInput() {
        GraphInput.validate(0, new int[][] {});
        GraphInput.validate(3, new int[][] {{0, 1}, {2, 2, -7}});
        assertThrows(IllegalArgumentException.class, () -> GraphInput.validate(-1, new int[][] {}));
        assertThrows(IllegalArgumentException.class, () -> GraphInput.validate(2, new int[][] {{0}}));
        assertThrows(IllegalArgumentException.class, () -> GraphInput.validate(2, new int[][] {{0, 1, 2, 3}}));
        assertThrows(IndexOutOfBoundsException.class, () -> GraphInput.validate(2, new int[][] {{0, 2}}));
        assertThrows(IndexOutOfBoundsException.class, () -> GraphInput.validate(2, new int[][] {{-1, 0}}));
    }

    @Test
    void weightDefaultsToOne() {
        assertEquals(1, GraphInput.weight(new int[] {0, 1}));
        assertEquals(-4, GraphInput.weight(new int[] {0, 1, -4}));
    }

    @Test
    void normaliseSortsInsideAndAcrossGroups() {
        assertEquals(List.of(List.of(0, 3), List.of(1, 5), List.of(2, 4, 6)),
                GraphGroups.normalise(List.of(List.of(6, 2, 4), List.of(3, 0), List.of(5, 1))));
        assertEquals(List.of(), GraphGroups.normalise(List.of()));
    }

    @Test
    void unionFindMergesSetsOnce() {
        UnionFind sets = new UnionFind(5);
        assertTrue(sets.union(0, 1));
        assertTrue(sets.union(3, 4));
        assertFalse(sets.union(1, 0), "already in one set");
        assertFalse(sets.union(2, 2), "an element with itself (a self-loop)");
        assertTrue(sets.union(1, 4));
        assertEquals(sets.find(0), sets.find(3));
        assertNotEquals(sets.find(0), sets.find(2));
        assertThrows(IndexOutOfBoundsException.class, () -> sets.find(5));
        assertThrows(IllegalArgumentException.class, () -> new UnionFind(-1));
    }

    @Test
    void unionFindHandlesALongChain() {
        UnionFind sets = new UnionFind(100_000);
        for (int i = 1; i < 100_000; i++) {
            assertTrue(sets.union(i - 1, i));
        }
        assertEquals(sets.find(0), sets.find(99_999));
    }
}
