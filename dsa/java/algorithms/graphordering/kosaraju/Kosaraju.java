package algorithms.graphordering.kosaraju;

import algorithms.graphutil.GraphGroups;
import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Kosaraju's strongly connected components: two depth-first passes, the second one on the
 * transposed graph. O(V + E) time, O(V + E) space.
 *
 * <p>A strongly connected component (SCC) is a maximal group of vertices that can all reach each
 * other. Collapsing each SCC to one vertex always gives a DAG (the "condensation").
 *
 * @author Animesh Kumar Dubey
 */
public final class Kosaraju {

    private Kosaraju() {
        // static helpers only
    }

    /**
     * Strongly connected components of a directed graph. O(V + E).
     *
     * <ol>
     *   <li><b>Pass 1</b> on the original graph: DFS from {@code 0 .. n-1}, recording vertices in
     *       the order they <em>finish</em>.</li>
     *   <li><b>Pass 2</b> on the <em>transposed</em> graph (every edge reversed): take vertices in
     *       <em>decreasing</em> finish time; each DFS started from an unvisited one collects
     *       exactly one SCC.</li>
     * </ol>
     * Why: the vertex that finishes last lies in a "source" SCC of the condensation (nothing
     * outside it reaches it). In the transposed graph that SCC becomes a sink, so a DFS from it
     * cannot leak into other components. Removing it, the next-latest finisher is a source of
     * what remains, and so on. Running pass 2 on the original graph instead would leak and merge
     * components. A self-loop does not merge anything.
     *
     * @param n     number of vertices ({@code 0 .. n-1})
     * @param edges directed edges, each {@code {u, v}} or {@code {u, v, w}} (weights are ignored)
     * @return the SCCs, each ascending, ordered by smallest vertex; {@code []} when {@code n == 0}
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static List<List<Integer>> kosaraju(int n, int[][] edges) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, true);
        List<List<Integer>> transposed = new ArrayList<>(n);
        for (int v = 0; v < n; v++) {
            transposed.add(new ArrayList<>());
        }
        for (int u = 0; u < n; u++) {
            for (Edge e : adjacency.get(u)) {
                transposed.get(e.to()).add(u);
            }
        }

        boolean[] visited = new boolean[n];
        List<Integer> finishOrder = new ArrayList<>(n);
        for (int v = 0; v < n; v++) {
            if (!visited[v]) {
                recordFinish(adjacency, v, visited, finishOrder);
            }
        }

        boolean[] assigned = new boolean[n];
        List<List<Integer>> components = new ArrayList<>();
        for (int i = n - 1; i >= 0; i--) { // decreasing finish time
            int v = finishOrder.get(i);
            if (!assigned[v]) {
                List<Integer> component = new ArrayList<>();
                collect(transposed, v, assigned, component);
                components.add(component);
            }
        }
        return GraphGroups.normalise(components);
    }

    /** Pass 1: DFS on the original graph, appending each vertex when it finishes. */
    private static void recordFinish(List<List<Edge>> adjacency, int u, boolean[] visited, List<Integer> finishOrder) {
        visited[u] = true;
        for (Edge e : adjacency.get(u)) {
            if (!visited[e.to()]) {
                recordFinish(adjacency, e.to(), visited, finishOrder);
            }
        }
        finishOrder.add(u);
    }

    /** Pass 2: DFS on the transposed graph, collecting one SCC. */
    private static void collect(List<List<Integer>> transposed, int u, boolean[] assigned, List<Integer> component) {
        assigned[u] = true;
        component.add(u);
        for (int v : transposed.get(u)) {
            if (!assigned[v]) {
                collect(transposed, v, assigned, component);
            }
        }
    }

    /**
     * Demo of Kosaraju's algorithm: the strongly connected components of a directed graph (one
     * DFS for finish order, one on the reversed graph), a DAG where every vertex is alone, an
     * edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.graphordering.kosaraju.Kosaraju}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Kosaraju (strongly connected components) ==");
        // Two loops joined by a one-way edge: 0 -> 1 -> 2 -> 0, 2 -> 3, 3 -> 4 -> 3, and 5 alone.
        int[][] edges = {{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 3}};
        System.out.println("edges " + Arrays.deepToString(edges) + ", n = 6");
        // Reversing the edges keeps each SCC intact but blocks the 2 -> 3 escape between them.
        System.out.println("kosaraju -> " + kosaraju(6, edges));
        System.out.println("kosaraju(DAG [[0, 1], [1, 2]]) -> " + kosaraju(3, new int[][] {{0, 1}, {1, 2}}) + " (no cycles: every vertex alone)");
        // Edge case: no vertices.
        System.out.println("kosaraju(n = 0) -> " + kosaraju(0, new int[0][]));
        try {
            kosaraju(3, new int[][] {{0, 3}});
        } catch (IndexOutOfBoundsException e) {
            System.out.println("kosaraju(edge {0, 3}, n = 3) -> error: " + e.getMessage());
        }
    }
}
