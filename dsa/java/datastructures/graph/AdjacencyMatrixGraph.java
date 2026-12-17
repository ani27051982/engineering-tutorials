package datastructures.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A {@link Graph} stored as an n-by-n adjacency matrix: {@code matrix[u][v]} is {@code true}
 * iff there is an edge {@code u -> v}.
 *
 * <p>Checking or changing one edge is a single array access, O(1), but the matrix always takes
 * O(n²) space and listing a vertex's neighbours scans a whole row, O(n), even if it has none.
 * Use it for small or dense graphs (or when edge lookups dominate, as in Floyd-Warshall);
 * prefer {@link AdjacencyListGraph} for sparse ones.
 *
 * <p>Invariants: the diagonal is all {@code false} (no self-loops); undirected graphs keep the
 * matrix symmetric; {@code edgeCount} matches (an undirected edge counted once).
 *
 * <p>Complexity: addEdge, removeEdge, hasEdge O(1); neighbors, degree, inDegree O(n); edges
 * O(n²). Space O(n²).
 *
 * @author Animesh Kumar Dubey
 */
public final class AdjacencyMatrixGraph implements Graph {

    private final boolean directed;
    private final boolean[][] matrix;
    private int edgeCount;

    /**
     * Creates a graph with vertices {@code 0..n-1} and no edges. O(n²).
     *
     * @param n        number of vertices, {@code n >= 0}
     * @param directed whether edges are one-way
     * @throws IllegalArgumentException if {@code n < 0}
     */
    public AdjacencyMatrixGraph(int n, boolean directed) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be >= 0, got " + n);
        }
        this.directed = directed;
        this.matrix = new boolean[n][n];
    }

    /** {@inheritDoc} O(1). */
    @Override
    public boolean addEdge(int u, int v) {
        checkVertex(u);
        checkVertex(v);
        if (u == v) {
            throw new IllegalArgumentException("self-loop at " + u + " is not allowed");
        }
        if (matrix[u][v]) {
            return false;
        }
        matrix[u][v] = true;
        if (!directed) {
            matrix[v][u] = true; // keep the matrix symmetric
        }
        edgeCount++;
        return true;
    }

    /** {@inheritDoc} O(1). */
    @Override
    public boolean removeEdge(int u, int v) {
        checkVertex(u);
        checkVertex(v);
        if (!matrix[u][v]) {
            return false;
        }
        matrix[u][v] = false;
        if (!directed) {
            matrix[v][u] = false;
        }
        edgeCount--;
        return true;
    }

    /** {@inheritDoc} O(1). */
    @Override
    public boolean hasEdge(int u, int v) {
        checkVertex(u);
        checkVertex(v);
        return matrix[u][v];
    }

    /** {@inheritDoc} O(n): a row scan is naturally ascending. */
    @Override
    public List<Integer> neighbors(int u) {
        checkVertex(u);
        List<Integer> out = new ArrayList<>();
        for (int v = 0; v < matrix.length; v++) {
            if (matrix[u][v]) {
                out.add(v);
            }
        }
        return out;
    }

    /** {@inheritDoc} O(n): counts row {@code u}. */
    @Override
    public int degree(int u) {
        return neighbors(u).size();
    }

    /** {@inheritDoc} O(n): counts column {@code u}. */
    @Override
    public int inDegree(int u) {
        checkVertex(u);
        int count = 0;
        for (boolean[] row : matrix) {
            if (row[u]) {
                count++;
            }
        }
        return count;
    }

    /** {@inheritDoc} O(n²). */
    @Override
    public List<List<Integer>> edges() {
        List<List<Integer>> out = new ArrayList<>(edgeCount);
        for (int u = 0; u < matrix.length; u++) {
            // Undirected: read only the upper triangle, so each edge appears once with u < v.
            for (int v = directed ? 0 : u + 1; v < matrix.length; v++) {
                if (matrix[u][v]) {
                    out.add(List.of(u, v));
                }
            }
        }
        return out;
    }

    /** {@inheritDoc} O(1). */
    @Override
    public int vertexCount() {
        return matrix.length;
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
        Objects.checkIndex(v, matrix.length);
    }
}
