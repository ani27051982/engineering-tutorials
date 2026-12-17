package algorithms.graphutil;

import java.util.ArrayList;
import java.util.List;

/**
 * Support code shared by the graph algorithm lessons (not a lesson itself).
 *
 * <p>Every graph algorithm in this repo takes <em>plain inputs</em>: a vertex count {@code n}
 * (vertices are {@code 0 .. n-1}), an edge list where each edge is {@code {u, v}} or
 * {@code {u, v, w}} (weight 1 when omitted), a {@code directed} flag where it matters and a
 * source vertex where it matters. This class turns those inputs into adjacency lists.
 *
 * <p>Adjacency lists keep edge insertion order, and an undirected edge {@code u - v} is appended
 * to both {@code u}'s and {@code v}'s list at the moment it is read. Traversal orders depend on
 * this, which is why every language in the repo produces the same output.
 *
 * @author Animesh Kumar Dubey
 */
public final class GraphUtil {

    /**
     * One outgoing edge in an adjacency list.
     *
     * @param to     the neighbour vertex
     * @param weight the edge weight (1 for unweighted edges)
     */
    public record Edge(int to, int weight) {
    }

    private GraphUtil() {
        // static helpers only
    }

    /**
     * Builds adjacency lists from an edge list. O(V + E) time and space.
     *
     * @param n        number of vertices, {@code >= 0}
     * @param edges    each row is {@code {u, v}} or {@code {u, v, w}}
     * @param directed whether an edge {@code {u, v}} is one-way ({@code u -> v} only)
     * @return {@code adjacency.get(u)} = the edges leaving {@code u}, in insertion order; the
     *         lists are fresh and owned by the caller
     * @throws IllegalArgumentException  if {@code n} is negative or an edge has neither 2 nor 3 entries
     * @throws IndexOutOfBoundsException if an edge names a vertex outside {@code [0, n)}
     */
    public static List<List<Edge>> adjacencyLists(int n, int[][] edges, boolean directed) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be >= 0, got " + n);
        }
        List<List<Edge>> adjacency = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            adjacency.add(new ArrayList<>());
        }
        for (int[] edge : edges) {
            if (edge.length != 2 && edge.length != 3) {
                throw new IllegalArgumentException("an edge is {u, v} or {u, v, w}, got " + edge.length + " values");
            }
            int u = edge[0];
            int v = edge[1];
            int weight = edge.length == 3 ? edge[2] : 1;
            checkVertex(n, u);
            checkVertex(n, v);
            adjacency.get(u).add(new Edge(v, weight));
            if (!directed) {
                adjacency.get(v).add(new Edge(u, weight));
            }
        }
        return adjacency;
    }

    /**
     * Checks that {@code v} is a vertex of a graph with {@code n} vertices.
     *
     * @param n vertex count
     * @param v the vertex to check
     * @throws IndexOutOfBoundsException if {@code v} is outside {@code [0, n)}
     */
    public static void checkVertex(int n, int v) {
        if (v < 0 || v >= n) {
            throw new IndexOutOfBoundsException("vertex " + v + " not in [0, " + n + ")");
        }
    }
}
