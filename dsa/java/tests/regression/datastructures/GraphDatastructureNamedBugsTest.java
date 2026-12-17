package regression.datastructures;

import datastructures.graph.AdjacencyListGraph;
import datastructures.graph.AdjacencyMatrixGraph;
import datastructures.graph.Graph;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Named regression tests for both graph representations.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GraphDatastructureNamedBugsTest {

    private static List<Graph> undirected(int n) {
        return List.of(new AdjacencyListGraph(n, false), new AdjacencyMatrixGraph(n, false));
    }

    /** Removing only u -> v left v -> u behind, so neighbors(v) still listed u. */
    @Test
    void undirectedRemoveEdgeRemovesBothDirections() {
        for (Graph g : undirected(3)) {
            g.addEdge(0, 1);
            assertTrue(g.removeEdge(1, 0));
            assertFalse(g.hasEdge(0, 1));
            assertEquals(List.of(), g.neighbors(0));
            assertEquals(List.of(), g.neighbors(1));
            assertEquals(0, g.edgeCount());
        }
    }

    /** The matrix cannot hold a parallel edge or a self-loop, so the list must refuse them too. */
    @Test
    void graphRejectsParallelEdgesAndSelfLoops() {
        for (Graph g : undirected(3)) {
            assertTrue(g.addEdge(0, 2));
            assertFalse(g.addEdge(2, 0));
            assertFalse(g.addEdge(0, 2));
            assertThrows(IllegalArgumentException.class, () -> g.addEdge(1, 1));
            assertEquals(1, g.edgeCount());
            assertEquals(1, g.degree(0));
        }
    }

    /** edges() that walked every adjacency list reported each undirected edge twice. */
    @Test
    void undirectedEdgesListedOnce() {
        for (Graph g : undirected(4)) {
            g.addEdge(3, 0);
            g.addEdge(1, 2);
            g.addEdge(2, 0);
            assertEquals(List.of(List.of(0, 2), List.of(0, 3), List.of(1, 2)), g.edges());
        }
    }
}
