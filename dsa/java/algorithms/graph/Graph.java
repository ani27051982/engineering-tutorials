package algorithms.graph;

import datastructures.queue.CircularQueue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/**
 * A graph with vertices {@code 0 .. n-1} stored as adjacency lists, plus the four classic
 * algorithms that run on it: BFS, DFS, Dijkstra and topological sort (Kahn).
 *
 * <p>Adjacency lists keep edges in insertion order, and an undirected edge {@code u - v} is
 * appended to both {@code u}'s and {@code v}'s list at the moment it is added. Traversal
 * orders depend on this, which is why every language in the repo produces the same output.
 *
 * <p>Space O(V + E). Adding an edge is O(1).
 */
public final class Graph {

    /**
     * One outgoing edge in an adjacency list.
     *
     * @param to     the neighbour vertex
     * @param weight the edge weight (1 for unweighted graphs)
     */
    public record Edge(int to, int weight) {
    }

    private final List<List<Edge>> adjacency;
    private final boolean directed;
    private boolean hasNegativeWeight;

    /**
     * Creates a graph with {@code vertexCount} vertices and no edges.
     *
     * @param vertexCount number of vertices, {@code >= 0}
     * @param directed    whether edges are one-way
     * @throws IllegalArgumentException if {@code vertexCount} is negative
     */
    public Graph(int vertexCount, boolean directed) {
        if (vertexCount < 0) {
            throw new IllegalArgumentException("vertexCount must be >= 0, got " + vertexCount);
        }
        this.directed = directed;
        this.adjacency = new ArrayList<>(vertexCount);
        for (int i = 0; i < vertexCount; i++) {
            adjacency.add(new ArrayList<>());
        }
    }

    /**
     * Number of vertices.
     *
     * @return V
     */
    public int vertexCount() {
        return adjacency.size();
    }

    /**
     * Whether edges are one-way.
     *
     * @return {@code true} for a directed graph
     */
    public boolean isDirected() {
        return directed;
    }

    /**
     * Adds an edge of weight 1.
     *
     * @param u from vertex
     * @param v to vertex
     * @throws IndexOutOfBoundsException if a vertex does not exist
     */
    public void addEdge(int u, int v) {
        addEdge(u, v, 1);
    }

    /**
     * Adds a weighted edge {@code u -> v} (and {@code v -> u} when undirected). O(1).
     *
     * @param u      from vertex
     * @param v      to vertex
     * @param weight edge weight; negative weights are stored but rejected by {@link #dijkstra}
     * @throws IndexOutOfBoundsException if a vertex does not exist
     */
    public void addEdge(int u, int v, int weight) {
        checkVertex(u);
        checkVertex(v);
        adjacency.get(u).add(new Edge(v, weight));
        if (!directed) {
            adjacency.get(v).add(new Edge(u, weight));
        }
        hasNegativeWeight |= weight < 0;
    }

    /**
     * Outgoing edges of {@code u}, in insertion order.
     *
     * @param u a vertex
     * @return an unmodifiable view of its adjacency list
     */
    public List<Edge> neighbours(int u) {
        checkVertex(u);
        return Collections.unmodifiableList(adjacency.get(u));
    }

    /**
     * Breadth-first search: visits vertices in order of their distance (in edges) from
     * {@code source}. Uses the tutorial {@link CircularQueue} as its FIFO. O(V + E).
     *
     * <p>A vertex is marked seen when it is <em>enqueued</em>, not when it is dequeued;
     * otherwise it could be enqueued several times by different neighbours.
     *
     * @param source start vertex
     * @return vertices reachable from {@code source}, in visiting order
     */
    public List<Integer> bfs(int source) {
        checkVertex(source);
        boolean[] seen = new boolean[vertexCount()];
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
     * Depth-first search, recursive pre-order: record a vertex, then fully explore each unseen
     * neighbour in adjacency order before moving to the next one. O(V + E).
     *
     * <p>The recursion depth can reach V on a long path. That is fine for these lessons, but
     * for graphs with hundreds of thousands of vertices use an explicit stack.
     *
     * @param source start vertex
     * @return vertices reachable from {@code source}, in pre-order
     */
    public List<Integer> dfs(int source) {
        checkVertex(source);
        List<Integer> order = new ArrayList<>();
        dfsVisit(source, new boolean[vertexCount()], order);
        return order;
    }

    private void dfsVisit(int u, boolean[] seen, List<Integer> order) {
        seen[u] = true;
        order.add(u);
        for (Edge e : adjacency.get(u)) {
            if (!seen[e.to()]) {
                dfsVisit(e.to(), seen, order);
            }
        }
    }

    /**
     * Dijkstra's single-source shortest paths with a binary heap ({@link PriorityQueue}).
     * O((V + E) log V).
     *
     * <p>{@code PriorityQueue} has no decrease-key, so we push a new entry whenever a distance
     * improves and skip stale entries when they are polled ("lazy deletion"). Correctness needs
     * non-negative weights: once a vertex is polled with its smallest distance, no later path
     * can be shorter.
     *
     * @param source start vertex
     * @return {@code dist[v]} = length of the shortest path to v, or -1 if v is unreachable
     * @throws IllegalStateException if the graph has a negative edge weight
     */
    public long[] dijkstra(int source) {
        checkVertex(source);
        if (hasNegativeWeight) {
            throw new IllegalStateException("Dijkstra requires non-negative edge weights");
        }
        long[] dist = new long[vertexCount()];
        Arrays.fill(dist, Long.MAX_VALUE); // "infinity" while running
        dist[source] = 0;
        // Entries are {distance, vertex}, smallest distance first.
        PriorityQueue<long[]> heap = new PriorityQueue<>((x, y) -> Long.compare(x[0], y[0]));
        heap.add(new long[] {0, source});
        while (!heap.isEmpty()) {
            long[] entry = heap.poll();
            int u = (int) entry[1];
            if (entry[0] > dist[u]) {
                continue; // stale: we already found a shorter way to u
            }
            for (Edge e : adjacency.get(u)) {
                long candidate = dist[u] + e.weight();
                if (candidate < dist[e.to()]) {
                    dist[e.to()] = candidate;
                    heap.add(new long[] {candidate, e.to()});
                }
            }
        }
        for (int v = 0; v < dist.length; v++) {
            if (dist[v] == Long.MAX_VALUE) {
                dist[v] = -1; // public contract: -1 means unreachable
            }
        }
        return dist;
    }

    /**
     * Topological order by Kahn's algorithm. O(V + E).
     *
     * <p>Repeatedly output a vertex with no remaining incoming edges and "remove" its outgoing
     * edges. The FIFO queue (the tutorial {@link CircularQueue}) is seeded with the zero
     * in-degree vertices in ascending id, which makes the result deterministic. If some
     * vertices are never output, they sit on a cycle and no topological order exists.
     *
     * @return a topological order, or an empty list if the graph has a cycle
     * @throws IllegalStateException if the graph is undirected
     */
    public List<Integer> topologicalSort() {
        if (!directed) {
            throw new IllegalStateException("topological sort needs a directed graph");
        }
        int n = vertexCount();
        int[] inDegree = new int[n];
        for (List<Edge> edges : adjacency) {
            for (Edge e : edges) {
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

    private void checkVertex(int v) {
        if (v < 0 || v >= adjacency.size()) {
            throw new IndexOutOfBoundsException("vertex " + v + " not in [0, " + adjacency.size() + ")");
        }
    }
}
