package algorithms.graphtraversal.dfs;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Depth-first search: go as deep as possible along one path before backing up. O(V + E) time,
 * O(V) extra space (the recursion stack).
 *
 * @author Animesh Kumar Dubey
 */
public final class DepthFirstSearch {

    private DepthFirstSearch() {
        // static helpers only
    }

    /**
     * Depth-first search from {@code source}, recursive pre-order: record a vertex, then fully
     * explore each unseen neighbour in adjacency order before moving to the next one. O(V + E).
     *
     * <p>The recursion depth can reach V on a long path. That is fine for these lessons, but
     * for graphs with hundreds of thousands of vertices use an explicit stack (taking care to
     * push neighbours in reverse so the visiting order stays the same).
     *
     * @param n        number of vertices ({@code 0 .. n-1})
     * @param edges    each row is {@code {u, v}} or {@code {u, v, w}} (weights are ignored)
     * @param directed whether edges are one-way
     * @param source   start vertex
     * @return vertices reachable from {@code source}, in pre-order
     * @throws IndexOutOfBoundsException if {@code source} or an edge endpoint is not a vertex
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     */
    public static List<Integer> dfs(int n, int[][] edges, boolean directed, int source) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, directed);
        GraphUtil.checkVertex(n, source);
        List<Integer> order = new ArrayList<>();
        visit(adjacency, source, new boolean[n], order);
        return order;
    }

    private static void visit(List<List<Edge>> adjacency, int u, boolean[] seen, List<Integer> order) {
        seen[u] = true;
        order.add(u);
        for (Edge e : adjacency.get(u)) {
            if (!seen[e.to()]) {
                visit(adjacency, e.to(), seen, order);
            }
        }
    }

    /**
     * Demo of depth-first search: the pre-order in which a small graph is explored from vertex
     * 0 (compare it with BFS on the same graph), directed versus undirected, an edge case and a
     * caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.graphtraversal.dfs.DepthFirstSearch}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Depth-first search ==");
        //   0 - 1 - 3
        //   |   |
        //   2 - 4   5 (isolated)
        int[][] edges = {{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 4}};
        System.out.println("edges " + Arrays.deepToString(edges) + ", n = 6");
        // DFS follows one branch as deep as it goes before backing up: 0, 1, 3, then 4, 2.
        System.out.println("dfs(undirected, from 0) -> " + dfs(6, edges, false, 0) + " (BFS gives [0, 1, 2, 3, 4])");
        System.out.println("dfs(directed, from 0) -> " + dfs(6, edges, true, 0));
        System.out.println("dfs(directed, from 4) -> " + dfs(6, edges, true, 4) + " (no edge leaves 4)");
        // Edge case: a vertex with no edges is visited alone.
        System.out.println("dfs(undirected, from 5) -> " + dfs(6, edges, false, 5));
        try {
            dfs(6, new int[][] {{0, 1, 2, 3}}, false, 0);
        } catch (IllegalArgumentException e) {
            System.out.println("dfs(edge {0, 1, 2, 3}) -> error: " + e.getMessage());
        }
    }
}
