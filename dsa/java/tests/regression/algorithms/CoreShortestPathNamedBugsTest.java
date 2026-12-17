package regression.algorithms;

import algorithms.shortestpath.astar.AStar;
import algorithms.shortestpath.bellmanford.BellmanFord;
import algorithms.shortestpath.dijkstra.Dijkstra;
import algorithms.shortestpath.floydwarshall.FloydWarshall;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Named tests for shortest-path bugs that are easy to (re)introduce. Each method name says which
 * bug it guards against; the Javadoc says what the broken version did.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreShortestPathNamedBugsTest {

    /** {@code int} distances wrap around past 2^31 - 1 and come out negative. */
    @Test
    void dijkstraDistanceOverflow32Bit() {
        int[][] edges = {{0, 1, 1_000_000_000}, {1, 2, 1_000_000_000}, {2, 3, 1_000_000_000}};
        assertArrayEquals(new long[] {0, 1_000_000_000L, 2_000_000_000L, 3_000_000_000L}, Dijkstra.dijkstra(4, edges, true, 0));
        assertEquals(Arrays.asList(0L, 1_000_000_000L, 2_000_000_000L, 3_000_000_000L), BellmanFord.bellmanFord(4, edges, true, 0));
    }

    /** Dijkstra silently returns wrong distances with a negative weight instead of refusing. */
    @Test
    void dijkstraAcceptsNegativeWeights() {
        assertThrows(IllegalArgumentException.class, () -> Dijkstra.dijkstra(3, new int[][] {{0, 1, 2}, {1, 2, -1}}, true, 0));
    }

    /**
     * Relaxing from an unreachable tail (infinity + negative weight) makes an unreachable
     * negative cycle look reachable, and the call wrongly fails.
     */
    @Test
    void bellmanFordRelaxesFromUnreachableVertex() {
        assertEquals(Arrays.asList(0L, 1L, null, null),
                BellmanFord.bellmanFord(4, new int[][] {{0, 1, 1}, {2, 3, -1}, {3, 2, -1}}, true, 0));
    }

    /** One relaxation round is not enough when the edges are listed against the path order. */
    @Test
    void bellmanFordSinglePass() {
        assertEquals(Arrays.asList(0L, 1L, 2L, 3L, 4L),
                BellmanFord.bellmanFord(5, new int[][] {{3, 4, 1}, {2, 3, 1}, {1, 2, 1}, {0, 1, 1}}, true, 0));
    }

    /** Adding an undirected edge in one direction only hides the negative cycle u -> v -> u. */
    @Test
    void bellmanFordUndirectedNegativeEdgeNotReported() {
        assertThrows(IllegalArgumentException.class,
                () -> BellmanFord.bellmanFord(3, new int[][] {{0, 1, 2}, {1, 2, -1}}, false, 0));
    }

    /** With {@code k} as the inner loop, Floyd-Warshall misses paths with several intermediate stops. */
    @Test
    void floydWarshallKLoopNotOutermost() {
        Long[][] d = FloydWarshall.floydWarshall(4, new int[][] {{0, 1, 5}, {0, 3, 10}, {1, 2, 3}, {2, 3, 1}}, true);
        assertEquals(9L, d[0][3]);
        Long[][] u = FloydWarshall.floydWarshall(4, new int[][] {{0, 1, 1}, {1, 2, 2}, {2, 3, 3}, {0, 3, 10}}, false);
        assertEquals(6L, u[3][0]);
    }

    /**
     * Closing a cell when it is first pushed (not when popped), or an overestimating heuristic,
     * returns a longer path when the straight line leads into a dead end.
     */
    @Test
    void astarInadmissibleHeuristicOrClosedTooEarly() {
        assertEquals(10, AStar.astarGrid(new String[] {".......", "..###..", "....#..", "..###..", "......."},
                new int[] {2, 3}, new int[] {2, 5}));
        assertEquals(10, AStar.astarGrid(new String[] {".#...", ".#.#.", ".#.#.", "...#."}, new int[] {0, 0}, new int[] {0, 4}));
    }
}
