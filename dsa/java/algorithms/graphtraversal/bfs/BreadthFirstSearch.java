package algorithms.graphtraversal.bfs;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;
import datastructures.queue.CircularQueue;

import java.util.ArrayList;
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
}
