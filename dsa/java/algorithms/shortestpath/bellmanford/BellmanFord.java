package algorithms.shortestpath.bellmanford;

import algorithms.graphutil.GraphInput;
import algorithms.graphutil.GraphUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Bellman-Ford single-source shortest paths. Unlike Dijkstra it allows negative edge weights,
 * and it detects negative cycles. O(V * E) time, O(V) extra space.
 *
 * @author Animesh Kumar Dubey
 */
public final class BellmanFord {

    private BellmanFord() {
        // static helpers only
    }

    /**
     * Shortest distances from {@code source}, negative weights allowed. O(V * E).
     *
     * <p>A shortest path without cycles has at most {@code n - 1} edges. Relaxing every arc once
     * ("can I reach v cheaper through u?") extends correct distances by at least one more edge,
     * so after {@code n - 1} rounds every distance is final. If a further round still improves
     * something, some cycle reachable from the source has negative total weight and "shortest"
     * is undefined (you can loop forever): that is an error.
     *
     * <ul>
     *   <li>Arcs: each edge {@code u -> v}; an undirected edge contributes {@code u -> v} and
     *       {@code v -> u}, so a negative undirected edge is itself a negative cycle
     *       ({@code u -> v -> u}).</li>
     *   <li>Unreachable vertices stay {@code null} ("infinity"), and we never relax <em>from</em>
     *       them: infinity plus a negative weight must stay infinity. That is also why a negative
     *       cycle the source cannot reach does not cause an error.</li>
     *   <li>A round that changes nothing means the distances are final, so we stop early.</li>
     * </ul>
     *
     * @param n        number of vertices ({@code 0 .. n-1})
     * @param edges    each row is {@code {u, v}} (weight 1) or {@code {u, v, w}}; {@code w} may be negative
     * @param directed whether edges are one-way
     * @param source   start vertex
     * @return {@code dist.get(v)} = shortest distance to v, or {@code null} if v is unreachable
     *         (-1 cannot mean "unreachable" here: it is a real distance)
     * @throws IllegalArgumentException  if a negative cycle is reachable from {@code source},
     *                                   {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if {@code source} or an edge endpoint is not a vertex
     */
    public static List<Long> bellmanFord(int n, int[][] edges, boolean directed, int source) {
        GraphInput.validate(n, edges);
        GraphUtil.checkVertex(n, source);
        Long[] dist = new Long[n]; // null = not reached (yet)
        dist[source] = 0L;
        for (int round = 1; round < n; round++) {
            if (!relaxAll(edges, directed, dist)) {
                break; // nothing changed: distances are final
            }
        }
        if (relaxAll(edges, directed, dist)) {
            throw new IllegalArgumentException("a negative cycle is reachable from vertex " + source);
        }
        return new ArrayList<>(Arrays.asList(dist));
    }

    /** One round over every arc in edge order; returns whether any distance improved. */
    private static boolean relaxAll(int[][] edges, boolean directed, Long[] dist) {
        boolean changed = false;
        for (int[] edge : edges) {
            int w = GraphInput.weight(edge);
            changed |= relax(dist, edge[0], edge[1], w);
            if (!directed) {
                changed |= relax(dist, edge[1], edge[0], w);
            }
        }
        return changed;
    }

    /** Relaxes the arc {@code u -> v}; returns whether {@code dist[v]} improved. */
    private static boolean relax(Long[] dist, int u, int v, int w) {
        if (dist[u] == null) {
            return false; // never relax from an unreachable tail
        }
        long candidate = dist[u] + w;
        if (dist[v] == null || candidate < dist[v]) {
            dist[v] = candidate;
            return true;
        }
        return false;
    }

    /**
     * Demo of Bellman-Ford: shortest distances with a negative edge (which Dijkstra cannot
     * handle), an unreachable vertex, the undirected case and a caught error for a negative
     * cycle.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.shortestpath.bellmanford.BellmanFord}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Bellman-Ford ==");
        int[][] edges = {{0, 1, 4}, {0, 2, 5}, {2, 1, -3}, {1, 3, 2}};
        System.out.println("directed edges {u, v, w} " + Arrays.deepToString(edges) + ", n = 5");
        // 0 -> 2 -> 1 costs 5 - 3 = 2, cheaper than 0 -> 1 (4); n - 1 rounds of relaxing every
        // edge are enough because a shortest path has at most n - 1 edges.
        System.out.println("bellmanFord(directed, from 0) -> " + bellmanFord(5, edges, true, 0) + " (null: unreachable)");
        System.out.println("bellmanFord(undirected, positive weights) -> " + bellmanFord(3, new int[][] {{0, 1, 2}, {1, 2, 3}}, false, 0));
        // Edge case: the source alone.
        System.out.println("bellmanFord(n = 1, no edges) -> " + bellmanFord(1, new int[0][], true, 0));
        try {
            // 1 -> 2 -> 1 sums to -1: walking it again and again lowers the cost forever.
            bellmanFord(3, new int[][] {{0, 1, 1}, {1, 2, 1}, {2, 1, -2}}, true, 0);
        } catch (IllegalArgumentException e) {
            System.out.println("bellmanFord(cycle 1 -> 2 -> 1 of weight -1) -> error: " + e.getMessage());
        }
    }
}
