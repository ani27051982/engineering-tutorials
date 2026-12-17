package datastructures.graph;

import java.util.List;

/**
 * A simple, unweighted graph on the fixed vertices {@code 0..n-1}: the interface shared by
 * {@link AdjacencyListGraph} and {@link AdjacencyMatrixGraph}, so the two representations can be
 * swapped and compared.
 *
 * <p>"Simple" means no self-loops and no parallel edges (a matrix cell can only say "edge or
 * no edge", so both representations refuse them). In an undirected graph an edge is stored in
 * both directions but counted and listed once.
 *
 * <p>Errors: a vertex outside {@code 0..n-1} throws {@link IndexOutOfBoundsException}; a
 * self-loop throws {@link IllegalArgumentException}.
 *
 * <p>Note: this data structure returns neighbours in ascending order. The graph ALGORITHM
 * lessons use {@code algorithms.graphutil.GraphUtil} adjacency lists instead, which keep edge
 * insertion order; do not mix the two up.
 *
 * @author Animesh Kumar Dubey
 */
public interface Graph {

    /**
     * Adds the edge {@code u -> v} (and {@code v -> u} if undirected).
     *
     * @param u one endpoint (the source if directed)
     * @param v the other endpoint
     * @return {@code true} if added, {@code false} if it already existed
     * @throws IndexOutOfBoundsException if a vertex is out of range
     * @throws IllegalArgumentException  if {@code u == v}
     */
    boolean addEdge(int u, int v);

    /**
     * Removes the edge {@code u -> v} (both directions if undirected).
     *
     * @param u one endpoint
     * @param v the other endpoint
     * @return {@code true} if removed, {@code false} if absent
     * @throws IndexOutOfBoundsException if a vertex is out of range
     */
    boolean removeEdge(int u, int v);

    /**
     * Whether the edge {@code u -> v} exists.
     *
     * @param u one endpoint
     * @param v the other endpoint
     * @return {@code true} if present
     * @throws IndexOutOfBoundsException if a vertex is out of range
     */
    boolean hasEdge(int u, int v);

    /**
     * The neighbours of {@code u} (out-neighbours if directed), ascending.
     *
     * @param u a vertex
     * @return a new ascending list
     * @throws IndexOutOfBoundsException if {@code u} is out of range
     */
    List<Integer> neighbors(int u);

    /**
     * Undirected: number of neighbours; directed: out-degree.
     *
     * @param u a vertex
     * @return the degree
     * @throws IndexOutOfBoundsException if {@code u} is out of range
     */
    int degree(int u);

    /**
     * Directed: number of edges into {@code u}; undirected: same as {@link #degree}.
     *
     * @param u a vertex
     * @return the in-degree
     * @throws IndexOutOfBoundsException if {@code u} is out of range
     */
    int inDegree(int u);

    /**
     * Every edge as {@code [u, v]}, sorted lexicographically; an undirected edge appears once,
     * with {@code u < v}.
     *
     * @return a new list of two-element lists
     */
    List<List<Integer>> edges();

    /**
     * Number of vertices {@code n}.
     *
     * @return the vertex count
     */
    int vertexCount();

    /**
     * Number of edges (an undirected edge counts once).
     *
     * @return the edge count
     */
    int edgeCount();

    /**
     * Whether edges are one-way.
     *
     * @return {@code true} for a directed graph
     */
    boolean isDirected();
}
