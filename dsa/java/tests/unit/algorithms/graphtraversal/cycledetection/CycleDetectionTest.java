package unit.algorithms.graphtraversal.cycledetection;

import algorithms.graphtraversal.cycledetection.CycleDetection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link CycleDetection}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CycleDetectionTest {

    @Test
    void emptyAndEdgelessGraphsAreAcyclic() {
        assertFalse(CycleDetection.hasCycle(0, new int[][] {}, true));
        assertFalse(CycleDetection.hasCycle(0, new int[][] {}, false));
        assertFalse(CycleDetection.hasCycle(4, new int[][] {}, true));
        assertFalse(CycleDetection.hasCycle(4, new int[][] {}, false));
    }

    @Test
    void selfLoopIsACycleEitherWay() {
        assertTrue(CycleDetection.hasCycle(2, new int[][] {{1, 1}}, true));
        assertTrue(CycleDetection.hasCycle(2, new int[][] {{1, 1}}, false));
    }

    @Test
    @DisplayName("undirected: one edge is not a cycle, two parallel edges are")
    void undirectedParallelEdges() {
        assertFalse(CycleDetection.hasCycle(2, new int[][] {{0, 1}}, false));
        assertTrue(CycleDetection.hasCycle(2, new int[][] {{0, 1}, {1, 0}}, false));
        assertTrue(CycleDetection.hasCycle(3, new int[][] {{0, 1}, {1, 2}, {2, 0}}, false));
        assertFalse(CycleDetection.hasCycle(5, new int[][] {{0, 1}, {0, 2}, {1, 3}, {1, 4}}, false));
    }

    @Test
    @DisplayName("directed: two arcs u->v and v->u form a cycle, the diamond does not")
    void directedCases() {
        assertTrue(CycleDetection.hasCycle(2, new int[][] {{0, 1}, {1, 0}}, true));
        assertFalse(CycleDetection.hasCycle(4, new int[][] {{0, 1}, {0, 2}, {1, 3}, {2, 3}}, true));
        assertFalse(CycleDetection.hasCycle(2, new int[][] {{0, 1}, {0, 1}}, true), "parallel arcs, same direction");
        assertFalse(CycleDetection.hasCycle(4, new int[][] {{0, 1}, {2, 1}, {2, 3}, {3, 0}}, true), "cross edge");
    }

    @Test
    void cyclesOutsideVertexZerosComponentAreFound() {
        assertTrue(CycleDetection.hasCycle(4, new int[][] {{0, 1}, {2, 3}, {3, 2}}, true));
        assertTrue(CycleDetection.hasCycle(6, new int[][] {{0, 1}, {2, 3}, {3, 4}, {4, 5}, {5, 3}}, false));
    }

    @Test
    void weightsAreIgnored() {
        assertTrue(CycleDetection.hasCycle(3, new int[][] {{0, 1, -4}, {1, 2, 9}, {2, 0, 0}}, true));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> CycleDetection.hasCycle(2, new int[][] {{0, 5}}, true));
        assertThrows(IndexOutOfBoundsException.class, () -> CycleDetection.hasCycle(2, new int[][] {{0, 5}}, false));
        assertThrows(IllegalArgumentException.class, () -> CycleDetection.hasCycle(-1, new int[][] {}, false));
        assertThrows(IllegalArgumentException.class, () -> CycleDetection.hasCycle(2, new int[][] {{0}}, false));
    }
}
