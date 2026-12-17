package algorithms.shortestpath.dijkstra;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Dijkstra's single-source shortest paths for non-negative edge weights, with a binary heap.
 * O((V + E) log V) time, O(V + E) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class Dijkstra {

    private Dijkstra() {
        // static helpers only
    }

    /**
     * Shortest distances from {@code source} with a binary heap ({@link PriorityQueue}).
     * O((V + E) log V).
     *
     * <p>{@code PriorityQueue} has no decrease-key, so we push a new entry whenever a distance
     * improves and skip stale entries when they are polled ("lazy deletion"). Correctness needs
     * non-negative weights: once a vertex is polled with its smallest distance, no later path
     * can be shorter.
     *
     * @param n        number of vertices ({@code 0 .. n-1})
     * @param edges    each row is {@code {u, v}} (weight 1) or {@code {u, v, w}}
     * @param directed whether edges are one-way
     * @param source   start vertex
     * @return {@code dist[v]} = length of the shortest path to v, or -1 if v is unreachable
     * @throws IllegalArgumentException  if an edge weight is negative, {@code n} is negative or
     *                                   an edge is malformed
     * @throws IndexOutOfBoundsException if {@code source} or an edge endpoint is not a vertex
     */
    public static long[] dijkstra(int n, int[][] edges, boolean directed, int source) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, directed);
        GraphUtil.checkVertex(n, source);
        for (int[] edge : edges) {
            if (edge.length == 3 && edge[2] < 0) {
                throw new IllegalArgumentException("Dijkstra requires non-negative edge weights, got " + edge[2]);
            }
        }
        long[] dist = new long[n];
        Arrays.fill(dist, Long.MAX_VALUE); // "infinity" while running
        dist[source] = 0;
        // Entries are {distance, vertex}, smallest distance first.
        PriorityQueue<long[]> heap = new PriorityQueue<>((x, y) -> Long.compare(x[0], y[0]));
        heap.add(new long[] {0, source});
        while (!heap.isEmpty()) {
            long[] entry = heap.poll();
            int u = (int) entry[1];
            if (entry[0] > dist[u]) {
                continue; // stale: we already found a shorter way to u
            }
            for (Edge e : adjacency.get(u)) {
                long candidate = dist[u] + e.weight();
                if (candidate < dist[e.to()]) {
                    dist[e.to()] = candidate;
                    heap.add(new long[] {candidate, e.to()});
                }
            }
        }
        for (int v = 0; v < n; v++) {
            if (dist[v] == Long.MAX_VALUE) {
                dist[v] = -1; // public contract: -1 means unreachable
            }
        }
        return dist;
    }
}
