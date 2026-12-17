package unit.algorithms.graphutil;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link GraphUtil}, the edge-list to adjacency-list helper.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GraphUtilTest {

    @Test
    @DisplayName("an undirected edge is added to both adjacency lists")
    void undirectedEdgeGoesBothWays() {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(2, new int[][] {{0, 1, 7}}, false);
        assertEquals(List.of(new Edge(1, 7)), adjacency.get(0));
        assertEquals(List.of(new Edge(0, 7)), adjacency.get(1));
    }

    @Test
    void directedEdgeGoesOneWay() {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(2, new int[][] {{0, 1}}, true);
        assertEquals(List.of(new Edge(1, 1)), adjacency.get(0), "weight defaults to 1");
        assertEquals(List.of(), adjacency.get(1));
    }

    @Test
    @DisplayName("adjacency lists keep edge insertion order")
    void keepsInsertionOrder() {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(4, new int[][] {{0, 3}, {0, 1}, {2, 0}}, false);
        assertEquals(List.of(new Edge(3, 1), new Edge(1, 1), new Edge(2, 1)), adjacency.get(0));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> GraphUtil.adjacencyLists(2, new int[][] {{0, 2}}, false));
        assertThrows(IndexOutOfBoundsException.class, () -> GraphUtil.adjacencyLists(2, new int[][] {{-1, 0}}, true));
        assertThrows(IllegalArgumentException.class, () -> GraphUtil.adjacencyLists(-1, new int[][] {}, true));
        assertThrows(IllegalArgumentException.class, () -> GraphUtil.adjacencyLists(2, new int[][] {{0}}, true));
        assertThrows(IndexOutOfBoundsException.class, () -> GraphUtil.checkVertex(3, 3));
        assertDoesNotThrow(() -> GraphUtil.checkVertex(3, 2));
    }
}
