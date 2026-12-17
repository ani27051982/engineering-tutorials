package algorithms.graphtraversal.cycledetection;

import algorithms.graphutil.GraphInput;
import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Cycle detection with depth-first search, for directed and undirected multigraphs (self-loops
 * and parallel edges allowed). O(V + E) time, O(V + E) space.
 *
 * <p>The two cases need different rules:
 * <ul>
 *   <li><b>Directed:</b> a cycle exists iff DFS finds an edge to a vertex that is still on the
 *       recursion stack (GREY). An edge to a finished (BLACK) vertex is a cross or forward edge,
 *       not a cycle: in the diamond {@code 0->1->3, 0->2->3}, vertex 3 is reached twice but
 *       there is no cycle.</li>
 *   <li><b>Undirected:</b> every edge can be walked both ways, so seeing the vertex we just came
 *       from is not a cycle; seeing any other visited vertex is. We skip only the <em>edge</em>
 *       we arrived by (tracked by its index), not every edge back to the parent: two parallel
 *       edges {@code u - v} form a cycle of length 2.</li>
 * </ul>
 * A self-loop is a cycle in both cases. DFS is started from every unvisited vertex in ascending
 * order, so a cycle in a part of the graph that vertex 0 cannot reach is still found.
 *
 * @author Animesh Kumar Dubey
 */
public final class CycleDetection {

    private static final int WHITE = 0; // not visited yet
    private static final int GREY = 1;  // on the recursion stack
    private static final int BLACK = 2; // finished

    private CycleDetection() {
        // static helpers only
    }

    /**
     * Reports whether the graph contains a cycle. O(V + E). Weights are ignored.
     *
     * <p>The DFS is recursive, so its depth can reach V on a long path; fine for lessons, use an
     * explicit stack for very large graphs.
     *
     * @param n        number of vertices ({@code 0 .. n-1})
     * @param edges    each row is {@code {u, v}} or {@code {u, v, w}}
     * @param directed whether edges are one-way
     * @return {@code true} if some cycle exists (a self-loop counts; so do two parallel
     *         undirected edges)
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static boolean hasCycle(int n, int[][] edges, boolean directed) {
        return directed ? hasDirectedCycle(n, edges) : hasUndirectedCycle(n, edges);
    }

    private static boolean hasDirectedCycle(int n, int[][] edges) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, true);
        int[] colour = new int[n];
        for (int start = 0; start < n; start++) {
            if (colour[start] == WHITE && reachesGrey(adjacency, start, colour)) {
                return true;
            }
        }
        return false;
    }

    /** Three-colour DFS: true if an edge from {@code u}'s subtree leads back onto the stack. */
    private static boolean reachesGrey(List<List<Edge>> adjacency, int u, int[] colour) {
        colour[u] = GREY;
        for (Edge e : adjacency.get(u)) {
            if (colour[e.to()] == GREY) {
                return true; // back edge (a self-loop is the shortest one)
            }
            if (colour[e.to()] == WHITE && reachesGrey(adjacency, e.to(), colour)) {
                return true;
            }
            // BLACK: already finished, nothing there leads back to u's stack
        }
        colour[u] = BLACK;
        return false;
    }

    private static boolean hasUndirectedCycle(int n, int[][] edges) {
        GraphInput.validate(n, edges);
        // adjacency.get(u) holds {neighbour, edge index}, so we can tell parallel edges apart.
        List<List<int[]>> adjacency = new ArrayList<>(n);
        for (int v = 0; v < n; v++) {
            adjacency.add(new ArrayList<>());
        }
        for (int i = 0; i < edges.length; i++) {
            int u = edges[i][0];
            int v = edges[i][1];
            adjacency.get(u).add(new int[] {v, i});
            adjacency.get(v).add(new int[] {u, i}); // a self-loop is added twice, like GraphUtil does
        }
        boolean[] visited = new boolean[n];
        for (int start = 0; start < n; start++) {
            if (!visited[start] && findsVisited(adjacency, start, -1, visited)) {
                return true;
            }
        }
        return false;
    }

    /** DFS that ignores only the edge it arrived by; any other edge to a visited vertex closes a cycle. */
    private static boolean findsVisited(List<List<int[]>> adjacency, int u, int arrivedBy, boolean[] visited) {
        visited[u] = true;
        for (int[] entry : adjacency.get(u)) {
            int v = entry[0];
            int edgeIndex = entry[1];
            if (edgeIndex == arrivedBy) {
                continue; // walking the same edge back is not a cycle
            }
            if (visited[v] || findsVisited(adjacency, v, edgeIndex, visited)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Demo of cycle detection: the three-colour DFS for directed graphs and the parent-edge DFS
     * for undirected graphs, on the same edges, plus a self-loop, an edge case and a caught
     * error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.graphtraversal.cycledetection.CycleDetection}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Cycle detection ==");
        int[][] triangle = {{0, 1}, {1, 2}, {0, 2}};
        System.out.println("edges " + Arrays.deepToString(triangle));
        // Undirected: 0-1-2-0 is a cycle. Directed: 0->1->2 and 0->2 never lead back to 0.
        System.out.println("hasCycle(undirected) -> " + hasCycle(3, triangle, false));
        System.out.println("hasCycle(directed) -> " + hasCycle(3, triangle, true) + " (a diamond, not a loop)");
        int[][] loop = {{0, 1}, {1, 2}, {2, 0}};
        // A back edge to a GREY vertex (still on the DFS stack) closes a directed cycle.
        System.out.println("hasCycle(directed " + Arrays.deepToString(loop) + ") -> " + hasCycle(3, loop, true));
        // In an undirected tree, the edge back to the parent must not count as a cycle.
        System.out.println("hasCycle(undirected path [[0, 1], [1, 2]]) -> " + hasCycle(3, new int[][] {{0, 1}, {1, 2}}, false));
        System.out.println("hasCycle(self-loop [[1, 1]]) -> " + hasCycle(2, new int[][] {{1, 1}}, true));
        // Edge case: no vertices, no cycle.
        System.out.println("hasCycle(n = 0) -> " + hasCycle(0, new int[0][], false));
        try {
            hasCycle(3, new int[][] {{0, 5}}, true);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("hasCycle(edge {0, 5}, n = 3) -> error: " + e.getMessage());
        }
    }
}
