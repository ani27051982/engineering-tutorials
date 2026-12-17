package unit.algorithms.graphtraversal.bipartitecheck;

import algorithms.graphtraversal.bipartitecheck.BipartiteCheck;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link BipartiteCheck}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BipartiteCheckTest {

    @Test
    void evenCycleIsBipartite() {
        int[][] square = {{0, 1}, {1, 2}, {2, 3}, {3, 0}};
        assertTrue(BipartiteCheck.isBipartite(4, square));
        assertArrayEquals(new int[] {0, 1, 0, 1}, BipartiteCheck.bipartiteColoring(4, square));
    }

    @Test
    void oddCycleAndSelfLoopAreNot() {
        int[][] triangle = {{0, 1}, {1, 2}, {2, 0}};
        assertFalse(BipartiteCheck.isBipartite(3, triangle));
        assertArrayEquals(new int[] {}, BipartiteCheck.bipartiteColoring(3, triangle));
        assertFalse(BipartiteCheck.isBipartite(2, new int[][] {{0, 0}}));
    }

    @Test
    @DisplayName("empty graph: bipartite, and its colouring is empty too")
    void emptyGraph() {
        assertTrue(BipartiteCheck.isBipartite(0, new int[][] {}));
        assertArrayEquals(new int[] {}, BipartiteCheck.bipartiteColoring(0, new int[][] {}));
    }

    @Test
    @DisplayName("each component's smallest vertex gets colour 0")
    void canonicalColouring() {
        assertArrayEquals(new int[] {0, 0, 1, 0, 1}, BipartiteCheck.bipartiteColoring(5, new int[][] {{1, 2}, {3, 4}}));
        assertArrayEquals(new int[] {0, 1, 0, 1}, BipartiteCheck.bipartiteColoring(4, new int[][] {{3, 2}, {2, 1}, {1, 0}}));
    }

    @Test
    void oddCycleInALaterComponentIsFound() {
        assertFalse(BipartiteCheck.isBipartite(6, new int[][] {{0, 1}, {2, 3}, {3, 4}, {4, 2}, {5, 2}}));
    }

    @Test
    void parallelEdgesAreFine() {
        assertArrayEquals(new int[] {0, 1}, BipartiteCheck.bipartiteColoring(2, new int[][] {{0, 1}, {1, 0}}));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> BipartiteCheck.isBipartite(2, new int[][] {{0, 2}}));
        assertThrows(IndexOutOfBoundsException.class, () -> BipartiteCheck.bipartiteColoring(2, new int[][] {{0, 2}}));
        assertThrows(IllegalArgumentException.class, () -> BipartiteCheck.isBipartite(-1, new int[][] {}));
    }
}
