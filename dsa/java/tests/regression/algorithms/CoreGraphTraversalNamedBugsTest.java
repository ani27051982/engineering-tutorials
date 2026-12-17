package regression.algorithms;

import algorithms.graphtraversal.bfs.BreadthFirstSearch;
import algorithms.graphtraversal.bipartitecheck.BipartiteCheck;
import algorithms.graphtraversal.cycledetection.CycleDetection;
import algorithms.graphtraversal.dfs.DepthFirstSearch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Named tests for graph traversal bugs that are easy to (re)introduce. Each method name says
 * which bug it guards against; the Javadoc says what the broken version did.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreGraphTraversalNamedBugsTest {

    /** Marking a vertex seen when it is dequeued (not enqueued) lets it be enqueued twice and visited twice. */
    @Test
    void bfsMarksSeenOnDequeue() {
        assertEquals(List.of(0, 1, 4, 2, 3), BreadthFirstSearch.bfs(5, new int[][] {{0, 1}, {1, 2}, {2, 3}, {3, 4}, {4, 0}}, false, 0));
        assertEquals(List.of(0, 1, 2), BreadthFirstSearch.bfs(3, new int[][] {{0, 0}, {0, 1}, {0, 1}, {1, 2}}, false, 0));
    }

    /** An iterative DFS that pushes neighbours in adjacency order visits them in reverse. */
    @Test
    void iterativeDfsVisitsNeighboursInReverse() {
        assertEquals(List.of(0, 3, 4, 2, 1), DepthFirstSearch.dfs(5, new int[][] {{0, 3}, {0, 1}, {1, 4}, {3, 4}, {4, 2}}, true, 0));
        assertEquals(List.of(0, 1, 3, 2, 4, 5, 6),
                DepthFirstSearch.dfs(7, new int[][] {{0, 1}, {0, 2}, {1, 3}, {3, 2}, {2, 4}, {4, 5}, {5, 6}}, false, 0));
    }

    /** Treating "neighbour is visited" as a cycle without skipping the arrival edge calls every edge a cycle. */
    @Test
    void undirectedCycleCheckCountsParentEdge() {
        assertFalse(CycleDetection.hasCycle(2, new int[][] {{0, 1}}, false));
    }

    /** Skipping every edge back to the parent VERTEX (not just the arrival EDGE) misses parallel edges. */
    @Test
    void undirectedCycleCheckSkipsParallelEdge() {
        assertTrue(CycleDetection.hasCycle(2, new int[][] {{0, 1}, {0, 1}}, false));
    }

    /** A plain visited flag reports the diamond's second path into vertex 3 as a cycle. */
    @Test
    void directedCycleCheckUsesVisitedNotOnStack() {
        assertFalse(CycleDetection.hasCycle(4, new int[][] {{0, 1}, {0, 2}, {1, 3}, {2, 3}}, true));
        assertFalse(CycleDetection.hasCycle(4, new int[][] {{0, 1}, {2, 1}, {2, 3}, {3, 0}}, true));
    }

    /** Starting DFS only at vertex 0 misses cycles that vertex 0 cannot reach. */
    @Test
    void cycleCheckOnlyFromVertexZero() {
        assertTrue(CycleDetection.hasCycle(4, new int[][] {{0, 1}, {2, 3}, {3, 2}}, true));
        assertTrue(CycleDetection.hasCycle(6, new int[][] {{0, 1}, {2, 3}, {3, 4}, {4, 5}, {5, 3}}, false));
    }

    /** Colouring only vertex 0's component misses an odd cycle elsewhere. */
    @Test
    void bipartiteCheckIgnoresOtherComponents() {
        assertFalse(BipartiteCheck.isBipartite(6, new int[][] {{0, 1}, {2, 3}, {3, 4}, {4, 2}, {5, 2}}));
    }
}
