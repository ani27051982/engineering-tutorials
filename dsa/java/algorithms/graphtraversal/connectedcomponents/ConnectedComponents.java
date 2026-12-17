package algorithms.graphtraversal.connectedcomponents;

import algorithms.graphutil.GraphGroups;
import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

/**
 * Connected components of an undirected graph: the maximal groups of vertices that can reach
 * each other. O(V + E) time, O(V + E) space.
 *
 * <p>One traversal per component: scan the vertices in ascending order, and every time an
 * unvisited vertex is found, everything reachable from it is one new component. Every vertex and
 * edge is handled once in total, so all components together cost O(V + E).
 *
 * @author Animesh Kumar Dubey
 */
public final class ConnectedComponents {

    private ConnectedComponents() {
        // static helpers only
    }

    /**
     * Lists the connected components, treating every edge as undirected. O(V + E) plus
     * O(V log V) to sort each component. Weights are ignored; isolated vertices are singleton
     * components.
     *
     * <p>Uses an iterative DFS with an explicit stack (any traversal finds the same sets; only
     * the order inside a component differs, and we sort it). Because the outer loop starts a new
     * component at the smallest unvisited vertex, the components already come out ordered by
     * their smallest vertex: the result is in the repo's canonical form.
     *
     * @param n     number of vertices ({@code 0 .. n-1})
     * @param edges each row is {@code {u, v}} or {@code {u, v, w}}
     * @return the components, each ascending, ordered by smallest vertex; {@code []} when
     *         {@code n == 0}
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static List<List<Integer>> connectedComponents(int n, int[][] edges) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, false);
        boolean[] seen = new boolean[n];
        List<List<Integer>> components = new ArrayList<>();
        for (int start = 0; start < n; start++) {
            if (seen[start]) {
                continue;
            }
            List<Integer> component = new ArrayList<>();
            Deque<Integer> stack = new ArrayDeque<>();
            seen[start] = true; // mark when pushed, so no vertex is pushed twice
            stack.push(start);
            while (!stack.isEmpty()) {
                int u = stack.pop();
                component.add(u);
                for (Edge e : adjacency.get(u)) {
                    if (!seen[e.to()]) {
                        seen[e.to()] = true;
                        stack.push(e.to());
                    }
                }
            }
            components.add(component);
        }
        return GraphGroups.normalise(components); // sorts inside each component
    }

    /**
     * Demo of connected components: groups the vertices of an undirected graph by starting a
     * traversal from every vertex not seen yet. Shows isolated vertices, an edge case and a
     * caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.graphtraversal.connectedcomponents.ConnectedComponents}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Connected components ==");
        int[][] edges = {{0, 1}, {1, 2}, {3, 4}, {6, 5}};
        System.out.println("edges " + Arrays.deepToString(edges) + ", n = 8");
        // Each new traversal start is the smallest unseen vertex, so 7 (no edges) is its own group.
        System.out.println("connectedComponents -> " + connectedComponents(8, edges));
        System.out.println("connectedComponents(n = 3, no edges) -> " + connectedComponents(3, new int[0][]));
        // Edge case: no vertices, no components.
        System.out.println("connectedComponents(n = 0) -> " + connectedComponents(0, new int[0][]));
        try {
            connectedComponents(-1, new int[0][]);
        } catch (IllegalArgumentException e) {
            System.out.println("connectedComponents(n = -1) -> error: " + e.getMessage());
        }
    }
}
