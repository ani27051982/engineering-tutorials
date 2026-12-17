package unit.algorithms.graphtraversal.bfs;

import algorithms.graphtraversal.bfs.BreadthFirstSearch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link BreadthFirstSearch}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BreadthFirstSearchTest {

    /** 0-1, 0-2, 1-3, 1-4, 2-5 (an undirected tree). */
    private static final int[][] TREE = {{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 5}};

    @Test
    void bfsVisitsLevelByLevel() {
        assertEquals(List.of(0, 1, 2, 3, 4, 5), BreadthFirstSearch.bfs(6, TREE, false, 0));
    }

    @Test
    void bfsFollowsEdgeDirection() {
        int[][] edges = {{0, 1}, {2, 0}};
        assertEquals(List.of(0, 1), BreadthFirstSearch.bfs(3, edges, true, 0));
        assertEquals(List.of(0, 1, 2), BreadthFirstSearch.bfs(3, edges, false, 0));
    }

    @Test
    void bfsOnlyReachesConnectedVertices() {
        assertEquals(List.of(2), BreadthFirstSearch.bfs(3, new int[][] {{0, 1}}, false, 2));
    }

    @Test
    void invalidVerticesAreRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> BreadthFirstSearch.bfs(2, new int[][] {}, false, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> BreadthFirstSearch.bfs(2, new int[][] {{0, 2}}, false, 0));
    }
}
