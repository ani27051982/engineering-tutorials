package unit.algorithms.graphordering.topologicalsortkahn;

import algorithms.graphordering.topologicalsortkahn.TopologicalSortKahn;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link TopologicalSortKahn}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TopologicalSortKahnTest {

    @Test
    void topologicalSortRespectsEveryEdge() {
        int[][] edges = {{5, 2}, {5, 0}, {4, 0}, {4, 1}, {2, 3}, {3, 1}};
        List<Integer> order = TopologicalSortKahn.topologicalSort(6, edges);
        assertEquals(List.of(4, 5, 2, 0, 3, 1), order);
        for (int[] e : edges) {
            assertTrue(order.indexOf(e[0]) < order.indexOf(e[1]), "edge " + e[0] + "->" + e[1]);
        }
    }

    @Test
    void topologicalSortOfACycleIsEmpty() {
        assertEquals(List.of(), TopologicalSortKahn.topologicalSort(3, new int[][] {{0, 1}, {1, 2}, {2, 0}}));
    }

    @Test
    void verticesWithoutEdgesComeOutInAscendingOrder() {
        assertEquals(List.of(0, 1, 2), TopologicalSortKahn.topologicalSort(3, new int[][] {}));
        assertEquals(List.of(), TopologicalSortKahn.topologicalSort(0, new int[][] {}));
    }

    @Test
    void weightsAreIgnored() {
        assertEquals(List.of(1, 0), TopologicalSortKahn.topologicalSort(2, new int[][] {{1, 0, 9}}));
    }

    @Test
    void invalidVerticesAreRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> TopologicalSortKahn.topologicalSort(2, new int[][] {{0, 2}}));
    }
}
