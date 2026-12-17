package algorithms.graphordering.topologicalsortdfs;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Topological sort by depth-first search: a vertex finishes only after everything reachable
 * from it has finished, so the reverse of the finishing order puts every edge {@code u -> v}
 * with {@code u} before {@code v}. O(V + E) time, O(V + E) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class TopologicalSortDfs {

    private static final int WHITE = 0; // not visited yet
    private static final int GREY = 1;  // on the recursion stack
    private static final int BLACK = 2; // finished

    private TopologicalSortDfs() {
        // static helpers only
    }

    /**
     * Topological order of a directed graph from reverse DFS post-order. O(V + E).
     *
     * <p>DFS is started from vertices {@code 0, 1, ..., n-1} in ascending order (skipping visited
     * ones), neighbours in adjacency order, and a vertex is appended to {@code post} when it
     * <em>finishes</em>. For an edge {@code u -> v} in a DAG, {@code v} always finishes before
     * {@code u}: either DFS reaches {@code v} from {@code u}, or {@code v} was finished earlier.
     * So {@code post} reversed is a topological order. (Forgetting to reverse gives an order
     * where every edge points backwards.)
     *
     * <p>A neighbour that is still GREY (on the stack) means a cycle, and then no order exists.
     * Checking only a "visited" flag is not enough: it cannot tell a back edge (cycle) from an
     * edge to an already finished vertex (fine). With no edges and {@code n = 3} the result is
     * {@code [2, 1, 0]}, unlike Kahn's {@code [0, 1, 2]}: both are valid.
     *
     * @param n     number of vertices ({@code 0 .. n-1})
     * @param edges directed edges, each {@code {u, v}} or {@code {u, v, w}} (weights are ignored)
     * @return a topological order, or an empty list if the graph has a cycle (a self-loop counts)
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static List<Integer> topologicalSortDfs(int n, int[][] edges) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, true);
        int[] colour = new int[n];
        List<Integer> post = new ArrayList<>(n);
        for (int start = 0; start < n; start++) {
            if (colour[start] == WHITE && !finish(adjacency, start, colour, post)) {
                return List.of(); // cycle
            }
        }
        Collections.reverse(post);
        return post;
    }

    /** DFS from {@code u}; appends finished vertices to {@code post}; false if a cycle was found. */
    private static boolean finish(List<List<Edge>> adjacency, int u, int[] colour, List<Integer> post) {
        colour[u] = GREY;
        for (Edge e : adjacency.get(u)) {
            if (colour[e.to()] == GREY) {
                return false; // back edge: u -> ... -> e.to() -> ... -> u
            }
            if (colour[e.to()] == WHITE && !finish(adjacency, e.to(), colour, post)) {
                return false;
            }
        }
        colour[u] = BLACK;
        post.add(u);
        return true;
    }
}
