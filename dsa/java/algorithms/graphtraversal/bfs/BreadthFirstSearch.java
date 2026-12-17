package algorithms.graphtraversal.bfs;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;
import datastructures.queue.CircularQueue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Breadth-first search: visit vertices in order of their distance (in edges) from a source,
 * one "ring" at a time. O(V + E) time, O(V) extra space.
 *
 * @author Animesh Kumar Dubey
 */
public final class BreadthFirstSearch {

    private BreadthFirstSearch() {
        // static helpers only
    }

    /**
     * Breadth-first search from {@code source}. Uses the tutorial {@link CircularQueue} as its
     * FIFO. O(V + E).
     *
     * <p>A vertex is marked seen when it is <em>enqueued</em>, not when it is dequeued;
     * otherwise it could be enqueued several times by different neighbours.
     *
     * @param n        number of vertices ({@code 0 .. n-1})
     * @param edges    each row is {@code {u, v}} or {@code {u, v, w}} (weights are ignored)
     * @param directed whether edges are one-way
     * @param source   start vertex
     * @return vertices reachable from {@code source}, in visiting order
     * @throws IndexOutOfBoundsException if {@code source} or an edge endpoint is not a vertex
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     */
    public static List<Integer> bfs(int n, int[][] edges, boolean directed, int source) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, directed);
        GraphUtil.checkVertex(n, source);
        boolean[] seen = new boolean[n];
        List<Integer> order = new ArrayList<>();
        CircularQueue<Integer> queue = new CircularQueue<>();
        seen[source] = true;
        queue.enqueue(source);
        while (!queue.isEmpty()) {
            int u = queue.dequeue();
            order.add(u);
            for (Edge e : adjacency.get(u)) {
                if (!seen[e.to()]) {
                    seen[e.to()] = true;
                    queue.enqueue(e.to());
                }
            }
        }
        return order;
    }

    /**
     * Demo of breadth-first search: visits a small undirected graph level by level from vertex
     * 0, shows how direction changes what is reachable, then an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.graphtraversal.bfs.BreadthFirstSearch}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Breadth-first search ==");
        //   0 - 1 - 3
        //   |   |
        //   2 - 4   5 (isolated)
        int[][] edges = {{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 4}};
        System.out.println("edges " + Arrays.deepToString(edges) + ", n = 6");
        // A FIFO queue means every vertex at distance d is visited before any at distance d + 1.
        System.out.println("bfs(undirected, from 0) -> " + bfs(6, edges, false, 0) + " (5 is unreachable)");
        System.out.println("bfs(undirected, from 4) -> " + bfs(6, edges, false, 4));
        // Directed: edges only go u -> v, so from 3 nothing else can be reached.
        System.out.println("bfs(directed, from 1) -> " + bfs(6, edges, true, 1));
        System.out.println("bfs(directed, from 3) -> " + bfs(6, edges, true, 3));
        // Edge case: a single vertex with no edges.
        System.out.println("bfs(n = 1, no edges, from 0) -> " + bfs(1, new int[0][], false, 0));
        try {
            bfs(6, edges, false, 9);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("bfs(from 9) -> error: " + e.getMessage());
        }
    }
}
