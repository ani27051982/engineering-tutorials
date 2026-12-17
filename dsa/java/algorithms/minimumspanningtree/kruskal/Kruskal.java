package algorithms.minimumspanningtree.kruskal;

import algorithms.graphutil.GraphInput;
import algorithms.graphutil.UnionFind;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Kruskal's minimum spanning tree (forest): consider edges from cheapest to most expensive and
 * keep each one that joins two different components. O(E log E) time, O(V + E) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class Kruskal {

    private Kruskal() {
        // static helpers only
    }

    /**
     * Minimum spanning forest of an undirected graph. O(E log E) for the sort, plus
     * O(E α(V)) for the union-find operations.
     *
     * <p><b>Why greedy works (cut property):</b> the cheapest edge crossing any cut between two
     * groups of vertices belongs to some minimum spanning tree. When Kruskal looks at edge
     * {@code u - v} and {@code u}, {@code v} are in different components, that edge is the
     * cheapest one leaving {@code u}'s component (every cheaper edge was already considered), so
     * taking it is safe. If they are already connected, the edge would close a cycle and is
     * skipped; self-loops are therefore never chosen.
     *
     * <p>The sort is <em>stable</em> ({@code List.sort} on objects is guaranteed stable in Java),
     * so among equal weights the earlier input edge wins and the result is deterministic. A
     * disconnected graph is not an error: the result is a spanning forest with
     * {@code n - components} edges. Negative weights are fine.
     *
     * @param n     number of vertices ({@code 0 .. n-1})
     * @param edges undirected edges, each {@code {u, v}} (weight 1) or {@code {u, v, w}}
     * @return the accepted edges in acceptance order, each as {@code {u, v, w}} with the input's
     *         orientation and the weight filled in
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static int[][] kruskal(int n, int[][] edges) {
        GraphInput.validate(n, edges);
        List<int[]> byWeight = new ArrayList<>(edges.length);
        for (int[] edge : edges) {
            byWeight.add(new int[] {edge[0], edge[1], GraphInput.weight(edge)});
        }
        byWeight.sort(Comparator.comparingInt((int[] edge) -> edge[2])); // stable: ties keep input order
        UnionFind components = new UnionFind(n);
        List<int[]> tree = new ArrayList<>();
        for (int[] edge : byWeight) {
            if (tree.size() == n - 1) {
                break; // a spanning tree is complete; nothing else can be accepted
            }
            if (components.union(edge[0], edge[1])) { // false for self-loops and cycle-closing edges
                tree.add(edge);
            }
        }
        return tree.toArray(new int[0][]);
    }
}
