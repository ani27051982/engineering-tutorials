package unit.algorithms.shortestpath.dijkstra;

import algorithms.shortestpath.dijkstra.Dijkstra;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link Dijkstra}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DijkstraTest {

    @Test
    void dijkstraFindsCheaperIndirectPaths() {
        int[][] edges = {{0, 1, 4}, {0, 2, 1}, {2, 1, 2}, {1, 3, 1}, {3, 4, 3}}; // 0->2->1 costs 3 < 4
        assertArrayEquals(new long[] {0, 3, 1, 4, 7}, Dijkstra.dijkstra(5, edges, true, 0));
    }

    @Test
    void dijkstraMarksUnreachableWithMinusOne() {
        assertArrayEquals(new long[] {0, 5, -1}, Dijkstra.dijkstra(3, new int[][] {{0, 1, 5}}, true, 0));
    }

    @Test
    void dijkstraOnUndirectedUnweightedEdgesCountsHops() {
        assertArrayEquals(new long[] {2, 1, 0}, Dijkstra.dijkstra(3, new int[][] {{0, 1}, {1, 2}}, false, 2));
    }

    @Test
    void dijkstraRejectsNegativeWeights() {
        assertThrows(IllegalArgumentException.class, () -> Dijkstra.dijkstra(2, new int[][] {{0, 1, -1}}, true, 0));
    }

    @Test
    void invalidSourceIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> Dijkstra.dijkstra(2, new int[][] {}, true, 5));
    }
}
