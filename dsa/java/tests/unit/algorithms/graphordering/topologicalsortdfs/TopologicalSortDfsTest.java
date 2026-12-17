package unit.algorithms.graphordering.topologicalsortdfs;

import algorithms.graphordering.topologicalsortdfs.TopologicalSortDfs;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link TopologicalSortDfs}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TopologicalSortDfsTest {

    @Test
    void courseSchedule() {
        int[][] edges = {{5, 2}, {5, 0}, {4, 0}, {4, 1}, {2, 3}, {3, 1}};
        assertEquals(List.of(5, 4, 2, 3, 1, 0), TopologicalSortDfs.topologicalSortDfs(6, edges));
    }

    @Test
    @DisplayName("the post-order is reversed: a chain comes out in chain order")
    void chainIsReversedPostOrder() {
        assertEquals(List.of(0, 1, 2, 3), TopologicalSortDfs.topologicalSortDfs(4, new int[][] {{0, 1}, {1, 2}, {2, 3}}));
        assertEquals(List.of(2, 1, 0), TopologicalSortDfs.topologicalSortDfs(3, new int[][] {}));
    }

    @Test
    void cyclesGiveAnEmptyList() {
        assertEquals(List.of(), TopologicalSortDfs.topologicalSortDfs(3, new int[][] {{0, 1}, {1, 2}, {2, 0}}));
        assertEquals(List.of(), TopologicalSortDfs.topologicalSortDfs(3, new int[][] {{0, 1}, {1, 1}, {1, 2}}));
        assertEquals(List.of(), TopologicalSortDfs.topologicalSortDfs(4, new int[][] {{0, 1}, {2, 3}, {3, 2}}));
    }

    @Test
    @DisplayName("an edge to a finished vertex is not a cycle")
    void diamondAndParallelEdges() {
        assertEquals(List.of(0, 2, 1, 3), TopologicalSortDfs.topologicalSortDfs(4, new int[][] {{0, 1}, {0, 2}, {1, 3}, {2, 3}}));
        assertEquals(List.of(0, 1, 2), TopologicalSortDfs.topologicalSortDfs(3, new int[][] {{0, 1}, {0, 1}, {1, 2}}));
    }

    @Test
    void emptyGraph() {
        assertEquals(List.of(), TopologicalSortDfs.topologicalSortDfs(0, new int[][] {}));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> TopologicalSortDfs.topologicalSortDfs(2, new int[][] {{0, 2}}));
        assertThrows(IllegalArgumentException.class, () -> TopologicalSortDfs.topologicalSortDfs(-1, new int[][] {}));
    }
}
