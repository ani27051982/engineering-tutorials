package algorithms.graphtraversal.bipartitecheck;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

/**
 * Bipartite check: can the vertices be coloured with two colours so that every edge joins
 * different colours? Equivalently: does the graph have no odd-length cycle? O(V + E) time,
 * O(V + E) space.
 *
 * <p>BFS from an uncoloured vertex, giving it colour 0 and every neighbour the opposite colour of
 * the vertex it was reached from. Within one component the colouring is then forced, so an edge
 * between two vertices of the same colour proves an odd cycle. A self-loop joins a vertex to
 * itself and is therefore never bipartite. Edges are treated as undirected.
 *
 * @author Animesh Kumar Dubey
 */
public final class BipartiteCheck {

    private static final int UNCOLOURED = -1;

    private BipartiteCheck() {
        // static helpers only
    }

    /**
     * Reports whether the graph is bipartite. O(V + E). The empty graph is bipartite.
     *
     * @param n     number of vertices ({@code 0 .. n-1})
     * @param edges each row is {@code {u, v}} or {@code {u, v, w}} (weights are ignored)
     * @return {@code true} if a proper 2-colouring exists
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static boolean isBipartite(int n, int[][] edges) {
        return colour(n, edges) != null;
    }

    /**
     * A canonical 2-colouring: {@code colouring[v]} is 0 or 1, and in every component the
     * smallest vertex has colour 0. O(V + E).
     *
     * <p>A connected bipartite graph has exactly two 2-colourings (swap the colours), so fixing
     * the colour of one vertex per component pins the answer, whatever traversal order is used.
     * Start vertices are tried in ascending order, so each component starts at its smallest
     * vertex.
     *
     * @param n     number of vertices ({@code 0 .. n-1})
     * @param edges each row is {@code {u, v}} or {@code {u, v, w}} (weights are ignored)
     * @return one colour per vertex, or an empty array if the graph is not bipartite (note that
     *         {@code n == 0} also gives an empty array; use {@link #isBipartite} to tell them apart)
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static int[] bipartiteColoring(int n, int[][] edges) {
        int[] colouring = colour(n, edges);
        return colouring == null ? new int[0] : colouring;
    }

    /** The canonical colouring, or {@code null} as soon as an odd cycle is found. */
    private static int[] colour(int n, int[][] edges) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, false);
        int[] colour = new int[n];
        Arrays.fill(colour, UNCOLOURED);
        Deque<Integer> queue = new ArrayDeque<>();
        for (int start = 0; start < n; start++) { // every component, not just the one of vertex 0
            if (colour[start] != UNCOLOURED) {
                continue;
            }
            colour[start] = 0;
            queue.add(start);
            while (!queue.isEmpty()) {
                int u = queue.poll();
                for (Edge e : adjacency.get(u)) {
                    int v = e.to();
                    if (colour[v] == UNCOLOURED) {
                        colour[v] = 1 - colour[u];
                        queue.add(v);
                    } else if (colour[v] == colour[u]) {
                        return null; // same colour on both ends (a self-loop included): odd cycle
                    }
                }
            }
        }
        return colour;
    }
}
