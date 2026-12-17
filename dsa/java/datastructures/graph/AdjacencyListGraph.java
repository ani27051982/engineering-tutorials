package datastructures.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A {@link Graph} stored as adjacency lists: for every vertex, the list of its (out-)neighbours.
 *
 * <p>Space is O(V + E), so this is the representation for sparse graphs (most real graphs:
 * road networks, social graphs, dependency graphs), and iterating a vertex's neighbours costs
 * only its degree. The price is that {@code hasEdge} must scan a list: O(deg) instead of the
 * matrix's O(1). The lists are kept in insertion order and sorted on demand by
 * {@link #neighbors}.
 *
 * <p>Invariants: undirected edge {u, v} appears in both lists, directed edge u -> v only in u's
 * list; no list contains its own vertex or a duplicate; {@code edgeCount} matches.
 *
 * <p>Complexity: addEdge, removeEdge, hasEdge O(deg); neighbors O(deg log deg); degree O(1);
 * inDegree O(V + E) when directed (every list must be scanned), O(1) undirected; edges
 * O(V + E log E). Space O(V + E).
 *
 * @author Animesh Kumar Dubey
 */
public final class AdjacencyListGraph implements Graph {

    private final boolean directed;
    private final List<List<Integer>> adjacency;
    private int edgeCount;

    /**
     * Creates a graph with vertices {@code 0..n-1} and no edges. O(n).
     *
     * @param n        number of vertices, {@code n >= 0}
     * @param directed whether edges are one-way
     * @throws IllegalArgumentException if {@code n < 0}
     */
    public AdjacencyListGraph(int n, boolean directed) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be >= 0, got " + n);
        }
        this.directed = directed;
        this.adjacency = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            adjacency.add(new ArrayList<>());
        }
    }

    /** {@inheritDoc} O(deg(u)). */
    @Override
    public boolean addEdge(int u, int v) {
        checkVertex(u);
        checkVertex(v);
        if (u == v) {
            throw new IllegalArgumentException("self-loop at " + u + " is not allowed");
        }
        if (adjacency.get(u).contains(v)) {
            return false; // parallel edge refused
        }
        adjacency.get(u).add(v);
        if (!directed) {
            adjacency.get(v).add(u); // store both directions, count once
        }
        edgeCount++;
        return true;
    }

    /** {@inheritDoc} O(deg(u) + deg(v)). */
    @Override
    public boolean removeEdge(int u, int v) {
        checkVertex(u);
        checkVertex(v);
        // remove(Object), not remove(int index): we remove the VALUE v.
        if (!adjacency.get(u).remove(Integer.valueOf(v))) {
            return false;
        }
        if (!directed) {
            adjacency.get(v).remove(Integer.valueOf(u)); // both directions, or the edge half-survives
        }
        edgeCount--;
        return true;
    }

    /** {@inheritDoc} O(deg(u)). */
    @Override
    public boolean hasEdge(int u, int v) {
        checkVertex(u);
        checkVertex(v);
        return adjacency.get(u).contains(v);
    }

    /** {@inheritDoc} O(deg log deg). */
    @Override
    public List<Integer> neighbors(int u) {
        checkVertex(u);
        List<Integer> out = new ArrayList<>(adjacency.get(u));
        out.sort(null);
        return out;
    }

    /** {@inheritDoc} O(1). */
    @Override
    public int degree(int u) {
        checkVertex(u);
        return adjacency.get(u).size();
    }

    /** {@inheritDoc} O(V + E) if directed, O(1) if undirected. */
    @Override
    public int inDegree(int u) {
        checkVertex(u);
        if (!directed) {
            return degree(u);
        }
        int count = 0;
        for (List<Integer> list : adjacency) {
            if (list.contains(u)) {
                count++;
            }
        }
        return count;
    }

    /** {@inheritDoc} O(V + E log E). */
    @Override
    public List<List<Integer>> edges() {
        List<List<Integer>> out = new ArrayList<>(edgeCount);
        for (int u = 0; u < adjacency.size(); u++) {
            for (int v : neighbors(u)) {
                if (directed || u < v) { // undirected: list each edge once, smaller end first
                    out.add(List.of(u, v));
                }
            }
        }
        return out; // u ascending, then v ascending: already lexicographic
    }

    /** {@inheritDoc} O(1). */
    @Override
    public int vertexCount() {
        return adjacency.size();
    }

    /** {@inheritDoc} O(1). */
    @Override
    public int edgeCount() {
        return edgeCount;
    }

    /** {@inheritDoc} O(1). */
    @Override
    public boolean isDirected() {
        return directed;
    }

    private void checkVertex(int v) {
        Objects.checkIndex(v, adjacency.size());
    }

    /**
     * Demo of both graph representations behind the {@link Graph} interface: the same edges go
     * into an adjacency list and an adjacency matrix, undirected and directed, and both answer the
     * same queries. Ends with an edge case and two caught errors.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.graph.AdjacencyListGraph}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Graph: adjacency list vs adjacency matrix ==");
        // Programming to the interface: the demo code below does not care which one it holds.
        for (Graph g : List.<Graph>of(new AdjacencyListGraph(4, false), new AdjacencyMatrixGraph(4, false))) {
            String name = g.getClass().getSimpleName();
            g.addEdge(0, 2);
            g.addEdge(0, 1);
            g.addEdge(2, 3);
            System.out.println(name + ": addEdge 0-2, 0-1, 2-3 -> edges " + g.edges() + ", edgeCount " + g.edgeCount());
            System.out.println(name + ": addEdge(1, 0) -> " + g.addEdge(1, 0) + " (same undirected edge)");
            System.out.println(name + ": neighbors(0) -> " + g.neighbors(0) + ", degree(0) -> " + g.degree(0));
            System.out.println(name + ": hasEdge(3, 2) -> " + g.hasEdge(3, 2) + ", removeEdge(0, 2) -> " + g.removeEdge(0, 2) + ", edges " + g.edges());
        }
        Graph d = new AdjacencyListGraph(3, true);
        d.addEdge(0, 1);
        d.addEdge(2, 1);
        System.out.println("directed: 0->1, 2->1 -> hasEdge(1, 0) " + d.hasEdge(1, 0) + ", inDegree(1) " + d.inDegree(1) + ", out-degree(1) " + d.degree(1));
        // Edge case: a graph with no vertices is allowed.
        Graph empty = new AdjacencyMatrixGraph(0, false);
        System.out.println("0 vertices -> vertexCount " + empty.vertexCount() + ", edges " + empty.edges());
        try {
            d.addEdge(1, 1);
        } catch (IllegalArgumentException e) {
            System.out.println("addEdge(1, 1) -> error: " + e.getMessage());
        }
        try {
            d.addEdge(0, 7);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("addEdge(0, 7) -> error: " + e.getMessage());
        }
    }
}
