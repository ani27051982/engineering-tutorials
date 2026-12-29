package algorithms.graphordering.topologicalsortkahn;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;
import datastructures.queue.CircularQueue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Topological sort by Kahn's algorithm: repeatedly output a vertex that has no remaining
 * incoming edges. O(V + E) time, O(V + E) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class TopologicalSortKahn {

    private TopologicalSortKahn() {
        // static helpers only
    }

    /**
     * Topological order of a directed graph by Kahn's algorithm. O(V + E).
     *
     * <p>Output a vertex with no remaining incoming edges and "remove" its outgoing edges by
     * decrementing its neighbours' in-degrees. The FIFO queue (the tutorial
     * {@link CircularQueue}) is seeded with the zero in-degree vertices in ascending id, which
     * makes the result deterministic. If some vertices are never output, they sit on a cycle or
     * behind one (reachable from it), and no topological order exists.
     *
     * @param n     number of vertices ({@code 0 .. n-1})
     * @param edges directed edges, each {@code {u, v}} or {@code {u, v, w}} (weights are ignored)
     * @return a topological order, or an empty list if the graph has a cycle
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     */
    public static List<Integer> topologicalSort(int n, int[][] edges) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, true);
        int[] inDegree = new int[n];
        for (List<Edge> out : adjacency) {
            for (Edge e : out) {
                inDegree[e.to()]++;
            }
        }
        CircularQueue<Integer> ready = new CircularQueue<>();
        for (int v = 0; v < n; v++) {
            if (inDegree[v] == 0) {
                ready.enqueue(v);
            }
        }
        List<Integer> order = new ArrayList<>(n);
        while (!ready.isEmpty()) {
            int u = ready.dequeue();
            order.add(u);
            for (Edge e : adjacency.get(u)) {
                if (--inDegree[e.to()] == 0) {
                    ready.enqueue(e.to());
                }
            }
        }
        return order.size() == n ? order : List.of();
    }

    /**
     * Demo of Kahn's topological sort: orders course prerequisites by repeatedly taking a vertex
     * with no remaining incoming edges, reports a cycle as an empty order, then an edge case and
     * a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.graphordering.topologicalsortkahn.TopologicalSortKahn}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Topological sort (Kahn) ==");
        // u -> v means "u before v": 0 before 2, 1 before 2, 2 before 3, 1 before 4.
        int[][] edges = {{0, 2}, {1, 2}, {2, 3}, {1, 4}};
        System.out.println("edges " + Arrays.deepToString(edges) + ", n = 5");
        System.out.println("topologicalSort -> " + topologicalSort(5, edges) + " (every edge points forward)");
        // In a cycle no vertex ever reaches in-degree 0, so fewer than n vertices come out.
        int[][] cyclic = {{0, 1}, {1, 2}, {2, 0}};
        System.out.println("topologicalSort(cycle " + Arrays.deepToString(cyclic) + ") -> " + topologicalSort(3, cyclic) + " (no valid order)");
        // Edge case: no edges at all, so any order works; vertices come out in index order.
        System.out.println("topologicalSort(n = 3, no edges) -> " + topologicalSort(3, new int[0][]));
        try {
            topologicalSort(2, new int[][] {{0, 2}});
        } catch (IndexOutOfBoundsException e) {
            System.out.println("topologicalSort(edge {0, 2}, n = 2) -> error: " + e.getMessage());
        }
    }
}
