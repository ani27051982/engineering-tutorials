package unit.algorithms.graph;

import algorithms.graph.Graph;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Unit tests for {@link Graph}. */
@Tag("unit")
class GraphTest {

    /** 0-1, 0-2, 1-3, 1-4, 2-5 (an undirected tree). */
    private static Graph tree() {
        Graph g = new Graph(6, false);
        g.addEdge(0, 1);
        g.addEdge(0, 2);
        g.addEdge(1, 3);
        g.addEdge(1, 4);
        g.addEdge(2, 5);
        return g;
    }

    @Test
    @DisplayName("an undirected edge is added to both adjacency lists")
    void undirectedEdgeGoesBothWays() {
        Graph g = new Graph(2, false);
        g.addEdge(0, 1, 7);
        assertEquals(List.of(new Graph.Edge(1, 7)), g.neighbours(0));
        assertEquals(List.of(new Graph.Edge(0, 7)), g.neighbours(1));
    }

    @Test
    void directedEdgeGoesOneWay() {
        Graph g = new Graph(2, true);
        g.addEdge(0, 1);
        assertEquals(1, g.neighbours(0).size());
        assertEquals(0, g.neighbours(1).size());
    }

    @Test
    void bfsVisitsLevelByLevel() {
        assertEquals(List.of(0, 1, 2, 3, 4, 5), tree().bfs(0));
    }

    @Test
    void dfsGoesDeepFirst() {
        assertEquals(List.of(0, 1, 3, 4, 2, 5), tree().dfs(0));
    }

    @Test
    void traversalsOnlyReachConnectedVertices() {
        Graph g = new Graph(3, false);
        g.addEdge(0, 1);
        assertEquals(List.of(2), g.bfs(2));
        assertEquals(List.of(2), g.dfs(2));
    }

    @Test
    void dijkstraFindsCheaperIndirectPaths() {
        Graph g = new Graph(5, true);
        g.addEdge(0, 1, 4);
        g.addEdge(0, 2, 1);
        g.addEdge(2, 1, 2); // 0->2->1 costs 3 < 4
        g.addEdge(1, 3, 1);
        g.addEdge(3, 4, 3);
        assertArrayEquals(new long[] {0, 3, 1, 4, 7}, g.dijkstra(0));
    }

    @Test
    void dijkstraMarksUnreachableWithMinusOne() {
        Graph g = new Graph(3, true);
        g.addEdge(0, 1, 5);
        assertArrayEquals(new long[] {0, 5, -1}, g.dijkstra(0));
    }

    @Test
    void dijkstraRejectsNegativeWeights() {
        Graph g = new Graph(2, true);
        g.addEdge(0, 1, -1);
        assertThrows(IllegalStateException.class, () -> g.dijkstra(0));
    }

    @Test
    void topologicalSortRespectsEveryEdge() {
        Graph g = new Graph(6, true);
        int[][] edges = {{5, 2}, {5, 0}, {4, 0}, {4, 1}, {2, 3}, {3, 1}};
        for (int[] e : edges) {
            g.addEdge(e[0], e[1]);
        }
        List<Integer> order = g.topologicalSort();
        assertEquals(List.of(4, 5, 2, 0, 3, 1), order);
        for (int[] e : edges) {
            assertEquals(true, order.indexOf(e[0]) < order.indexOf(e[1]), "edge " + e[0] + "->" + e[1]);
        }
    }

    @Test
    void topologicalSortOfACycleIsEmpty() {
        Graph g = new Graph(3, true);
        g.addEdge(0, 1);
        g.addEdge(1, 2);
        g.addEdge(2, 0);
        assertEquals(List.of(), g.topologicalSort());
    }

    @Test
    void topologicalSortNeedsADirectedGraph() {
        assertThrows(IllegalStateException.class, () -> tree().topologicalSort());
    }

    @Test
    void invalidVerticesAreRejected() {
        Graph g = new Graph(2, false);
        assertThrows(IndexOutOfBoundsException.class, () -> g.addEdge(0, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> g.bfs(-1));
        assertThrows(IllegalArgumentException.class, () -> new Graph(-1, true));
    }
}
