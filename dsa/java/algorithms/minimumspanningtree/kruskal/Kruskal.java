package algorithms.minimumspanningtree.kruskal;

import algorithms.graphutil.GraphInput;
import algorithms.graphutil.UnionFind;

import java.util.ArrayList;
import java.util.Arrays;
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

    /**
     * Demo of Kruskal's algorithm: sorts the edges by weight and keeps each one that joins two
     * different trees (checked with union-find). Shows the total weight, a disconnected graph (a
     * spanning forest), an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.minimumspanningtree.kruskal.Kruskal}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Kruskal ==");
        int[][] edges = {{0, 1, 4}, {0, 2, 3}, {1, 2, 1}, {1, 3, 2}, {2, 3, 4}, {3, 4, 2}};
        System.out.println("edges {u, v, w} " + Arrays.deepToString(edges) + ", n = 5");
        int[][] mst = kruskal(5, edges);
        long total = 0;
        for (int[] e : mst) {
            total += e[2];
        }
        // {2, 3, 4} is skipped: 2 and 3 are already connected through 1, so it would close a cycle.
        System.out.println("kruskal -> " + Arrays.deepToString(mst) + " (n - 1 = 4 edges, total weight " + total + ")");
        // Disconnected input: no spanning tree exists, so the result is a minimum spanning forest.
        System.out.println("kruskal(n = 4, edges [[0, 1, 5], [2, 3, 1]]) -> " + Arrays.deepToString(kruskal(4, new int[][] {{0, 1, 5}, {2, 3, 1}})));
        // Edge case: a single vertex needs no edges.
        System.out.println("kruskal(n = 1, no edges) -> " + Arrays.deepToString(kruskal(1, new int[0][])));
        try {
            kruskal(3, new int[][] {{0, 1, 2, 3}});
        } catch (IllegalArgumentException e) {
            System.out.println("kruskal(edge {0, 1, 2, 3}) -> error: " + e.getMessage());
        }
    }
}
