package unit.algorithms.graphtraversal.dfs;

import algorithms.graphtraversal.dfs.DepthFirstSearch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link DepthFirstSearch}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DepthFirstSearchTest {

    /** 0-1, 0-2, 1-3, 1-4, 2-5 (an undirected tree). */
    private static final int[][] TREE = {{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 5}};

    @Test
    void dfsGoesDeepFirst() {
        assertEquals(List.of(0, 1, 3, 4, 2, 5), DepthFirstSearch.dfs(6, TREE, false, 0));
    }

    @Test
    void dfsHandlesCyclesWithoutLooping() {
        int[][] cycle = {{0, 1}, {1, 2}, {2, 0}};
        assertEquals(List.of(0, 1, 2), DepthFirstSearch.dfs(3, cycle, true, 0));
        assertEquals(List.of(1, 2, 0), DepthFirstSearch.dfs(3, cycle, true, 1));
    }

    @Test
    void dfsOnlyReachesConnectedVertices() {
        assertEquals(List.of(2), DepthFirstSearch.dfs(3, new int[][] {{0, 1}}, false, 2));
    }

    @Test
    void invalidVerticesAreRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> DepthFirstSearch.dfs(2, new int[][] {}, false, 2));
    }
}
