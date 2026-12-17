package algorithms.shortestpath.floydwarshall;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.Arrays;
import java.util.List;

/**
 * Floyd-Warshall all-pairs shortest paths: dynamic programming over the set of vertices allowed
 * as intermediate stops. Negative weights are allowed; negative cycles are reported. O(V^3) time,
 * O(V^2) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class FloydWarshall {

    private FloydWarshall() {
        // static helpers only
    }

    /**
     * Distances between every pair of vertices. O(V^3).
     *
     * <p>Let {@code d_k[i][j]} be the shortest {@code i -> j} distance using only vertices
     * {@code 0 .. k-1} as intermediate stops. Allowing vertex {@code k} too, the best path either
     * avoids {@code k} or goes {@code i -> k -> j}:
     * <pre>{@code d[i][j] = min(d[i][j], d[i][k] + d[k][j])}</pre>
     * The {@code k} loop must be the <em>outermost</em>: each round needs all pairs computed for
     * the previous {@code k}. One matrix is enough, because round {@code k} never changes
     * {@code d[i][k]} or {@code d[k][j]} (that would need a negative cycle through {@code k}).
     *
     * <p>Start: {@code d[i][i] = 0}, {@code d[u][v] = min(d[u][v], w)} for each edge (both
     * directions if undirected), so parallel edges keep the cheapest, a positive self-loop never
     * beats 0, and a negative self-loop makes {@code d[u][u] < 0}. {@code null} means "no path"
     * (infinity) and is skipped in the sums, so infinity plus a negative weight stays infinity.
     * At the end, {@code d[i][i] < 0} for any {@code i} means a negative cycle somewhere, and the
     * whole call fails.
     *
     * @param n        number of vertices ({@code 0 .. n-1})
     * @param edges    each row is {@code {u, v}} (weight 1) or {@code {u, v, w}}; {@code w} may be negative
     * @param directed whether edges are one-way
     * @return {@code d[i][j]} = shortest distance, or {@code null} if j is unreachable from i;
     *         an empty matrix when {@code n == 0}
     * @throws IllegalArgumentException  if the graph has a negative cycle (anywhere), {@code n}
     *                                   is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static Long[][] floydWarshall(int n, int[][] edges, boolean directed) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, directed);
        Long[][] d = new Long[n][n]; // all null = no path yet
        for (int u = 0; u < n; u++) {
            d[u][u] = 0L;
            for (Edge e : adjacency.get(u)) {
                if (d[u][e.to()] == null || e.weight() < d[u][e.to()]) {
                    d[u][e.to()] = (long) e.weight();
                }
            }
        }
        for (int k = 0; k < n; k++) {
            for (int i = 0; i < n; i++) {
                if (d[i][k] == null) {
                    continue; // no i -> k path: k cannot help any i -> j
                }
                for (int j = 0; j < n; j++) {
                    if (d[k][j] == null) {
                        continue;
                    }
                    long viaK = d[i][k] + d[k][j];
                    if (d[i][j] == null || viaK < d[i][j]) {
                        d[i][j] = viaK;
                    }
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (d[i][i] < 0) {
                throw new IllegalArgumentException("the graph has a negative cycle through vertex " + i);
            }
        }
        return d;
    }

    /**
     * Demo of Floyd-Warshall: the all-pairs distance matrix of a small directed graph with a
     * negative edge, the undirected case, an edge case and a caught error for a negative cycle.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.shortestpath.floydwarshall.FloydWarshall}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Floyd-Warshall ==");
        int[][] edges = {{0, 1, 3}, {1, 2, -2}, {0, 2, 4}, {2, 3, 1}};
        System.out.println("directed edges {u, v, w} " + Arrays.deepToString(edges) + ", n = 4");
        // k is the OUTER loop: after round k, d[i][j] uses only vertices 0..k as stops.
        Long[][] d = floydWarshall(4, edges, true);
        for (int i = 0; i < d.length; i++) {
            System.out.println("  from " + i + " -> " + Arrays.toString(d[i]) + (i == 0 ? " (null: unreachable)" : ""));
        }
        System.out.println("floydWarshall(undirected [[0, 1, 5], [1, 2, 1]]) -> " + Arrays.deepToString(floydWarshall(3, new int[][] {{0, 1, 5}, {1, 2, 1}}, false)));
        // Edge case: no vertices gives an empty matrix.
        System.out.println("floydWarshall(n = 0) -> " + Arrays.deepToString(floydWarshall(0, new int[0][], true)));
        try {
            floydWarshall(2, new int[][] {{0, 1, 1}, {1, 0, -2}}, true);
        } catch (IllegalArgumentException e) {
            System.out.println("floydWarshall(cycle 0 -> 1 -> 0 of weight -1) -> error: " + e.getMessage());
        }
    }
}
