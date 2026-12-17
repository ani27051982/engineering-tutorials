package unit.datastructures.graph;

import datastructures.graph.AdjacencyMatrixGraph;
import datastructures.graph.Graph;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link AdjacencyMatrixGraph}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AdjacencyMatrixGraphTest {

    @Test
    void emptyAndZeroVertexGraphs() {
        Graph g = new AdjacencyMatrixGraph(0, false);
        assertEquals(0, g.vertexCount());
        assertEquals(List.of(), g.edges());
        assertThrows(IndexOutOfBoundsException.class, () -> g.neighbors(0));
        assertThrows(IllegalArgumentException.class, () -> new AdjacencyMatrixGraph(-1, true));
        Graph h = new AdjacencyMatrixGraph(3, true);
        assertEquals(0, h.edgeCount());
        assertEquals(List.of(), h.neighbors(2));
    }

    @Test
    void undirectedGraph() {
        Graph g = new AdjacencyMatrixGraph(4, false);
        assertFalse(g.isDirected());
        assertTrue(g.addEdge(2, 0));
        assertTrue(g.addEdge(0, 1));
        assertTrue(g.addEdge(3, 0));
        assertFalse(g.addEdge(1, 0));
        assertTrue(g.hasEdge(0, 2));
        assertTrue(g.hasEdge(2, 0));
        assertEquals(List.of(1, 2, 3), g.neighbors(0));
        assertEquals(3, g.degree(0));
        assertEquals(3, g.inDegree(0));
        assertEquals(List.of(List.of(0, 1), List.of(0, 2), List.of(0, 3)), g.edges());
        assertEquals(3, g.edgeCount());
        assertTrue(g.removeEdge(2, 0));
        assertFalse(g.removeEdge(2, 0));
        assertEquals(List.of(), g.neighbors(2));
    }

    @Test
    void directedGraph() {
        Graph g = new AdjacencyMatrixGraph(3, true);
        assertTrue(g.isDirected());
        assertTrue(g.addEdge(0, 1));
        assertTrue(g.addEdge(1, 0)); // the opposite direction is a different edge
        assertTrue(g.addEdge(2, 1));
        assertFalse(g.hasEdge(1, 2));
        assertEquals(1, g.degree(1));
        assertEquals(2, g.inDegree(1));
        assertEquals(List.of(List.of(0, 1), List.of(1, 0), List.of(2, 1)), g.edges());
        assertTrue(g.removeEdge(1, 0));
        assertTrue(g.hasEdge(0, 1));
        assertEquals(2, g.edgeCount());
    }

    @Test
    @DisplayName("bad vertices and self-loops throw and change nothing")
    void errors() {
        Graph g = new AdjacencyMatrixGraph(2, false);
        g.addEdge(0, 1);
        assertThrows(IndexOutOfBoundsException.class, () -> g.addEdge(0, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> g.addEdge(-1, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> g.removeEdge(0, 5));
        assertThrows(IndexOutOfBoundsException.class, () -> g.hasEdge(2, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> g.degree(2));
        assertThrows(IndexOutOfBoundsException.class, () -> g.inDegree(-1));
        assertThrows(IllegalArgumentException.class, () -> g.addEdge(1, 1));
        assertEquals(1, g.edgeCount());
        assertEquals(List.of(List.of(0, 1)), g.edges());
    }

    @Test
    @DisplayName("random edges agree with a set of pairs")
    void matchesEdgeSet() {
        Random random = new Random(21);
        for (boolean directed : new boolean[] {false, true}) {
            Graph g = new AdjacencyMatrixGraph(8, directed);
            Set<List<Integer>> model = new TreeSet<>((a, b) -> a.get(0).equals(b.get(0))
                    ? Integer.compare(a.get(1), b.get(1)) : Integer.compare(a.get(0), b.get(0)));
            for (int step = 0; step < 500; step++) {
                int u = random.nextInt(8);
                int v = random.nextInt(8);
                if (u == v) {
                    continue;
                }
                List<Integer> key = directed ? List.of(u, v) : List.of(Math.min(u, v), Math.max(u, v));
                if (random.nextBoolean()) {
                    assertEquals(model.add(key), g.addEdge(u, v));
                } else {
                    assertEquals(model.remove(key), g.removeEdge(u, v));
                }
            }
            assertEquals(new ArrayList<>(model), g.edges());
            assertEquals(model.size(), g.edgeCount());
        }
    }
}
