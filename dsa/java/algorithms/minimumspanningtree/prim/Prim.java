package algorithms.minimumspanningtree.prim;

import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Prim's minimum spanning tree (forest), lazy version with a binary heap: grow one tree from a
 * start vertex, always adding the cheapest edge that leaves the tree. O(E log E) time, O(V + E)
 * space.
 *
 * @author Animesh Kumar Dubey
 */
public final class Prim {

    private Prim() {
        // static helpers only
    }

    /**
     * Minimum spanning forest of an undirected graph. O(E log E).
     *
     * <ol>
     *   <li>Put vertex 0 in the tree and push all its edges on a min-heap ordered by weight.</li>
     *   <li>Pop the cheapest edge {@code u -> v}. If {@code v} is already in the tree the entry
     *       is <em>stale</em> (a cheaper edge reached {@code v} first, or it is a self-loop):
     *       skip it. Otherwise add the edge, put {@code v} in the tree and push {@code v}'s edges
     *       to vertices outside the tree.</li>
     *   <li>When the heap empties, the current component is spanned. Restart from the smallest
     *       vertex not yet in the forest, so a disconnected graph gets a spanning forest.</li>
     * </ol>
     * Correct by the cut property: the popped edge is the cheapest one crossing the cut between
     * the tree and the rest. "Lazy" means we do not decrease keys; we leave old entries in the
     * heap and skip them, which is why the heap holds up to E entries.
     *
     * <p>Ties between equal weights are broken arbitrarily by the heap, so when several minimum
     * spanning trees exist this may pick a different (equally cheap) edge set than Kruskal.
     *
     * @param n     number of vertices ({@code 0 .. n-1})
     * @param edges undirected edges, each {@code {u, v}} (weight 1) or {@code {u, v, w}}
     * @return the chosen edges as {@code {u, v, w}} with {@code u} the endpoint already in the tree
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static int[][] prim(int n, int[][] edges) {
        List<List<Edge>> adjacency = GraphUtil.adjacencyLists(n, edges, false);
        boolean[] inTree = new boolean[n];
        // Entries are {u, v, w}: the edge u -> v leaving the tree at u.
        PriorityQueue<int[]> heap = new PriorityQueue<>(Comparator.comparingInt((int[] e) -> e[2]));
        List<int[]> forest = new ArrayList<>();
        for (int root = 0; root < n; root++) {
            if (inTree[root]) {
                continue;
            }
            addToTree(adjacency, root, inTree, heap); // a new tree of the forest
            while (!heap.isEmpty()) {
                int[] edge = heap.poll();
                int v = edge[1];
                if (inTree[v]) {
                    continue; // stale entry: v joined the tree through a cheaper edge
                }
                forest.add(edge);
                addToTree(adjacency, v, inTree, heap);
            }
        }
        return forest.toArray(new int[0][]);
    }

    /** Marks {@code u} as in the tree and pushes its edges to vertices still outside. */
    private static void addToTree(List<List<Edge>> adjacency, int u, boolean[] inTree, PriorityQueue<int[]> heap) {
        inTree[u] = true;
        for (Edge e : adjacency.get(u)) {
            if (!inTree[e.to()]) { // also drops self-loops
                heap.add(new int[] {u, e.to(), e.weight()});
            }
        }
    }

    /**
     * Demo of Prim's algorithm: grows one tree from vertex 0, always adding the cheapest edge
     * that leaves it. Uses the same graph as the Kruskal demo (same total weight, different edge
     * order), plus a disconnected graph, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.minimumspanningtree.prim.Prim}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Prim ==");
        int[][] edges = {{0, 1, 4}, {0, 2, 3}, {1, 2, 1}, {1, 3, 2}, {2, 3, 4}, {3, 4, 2}};
        System.out.println("edges {u, v, w} " + Arrays.deepToString(edges) + ", n = 5");
        int[][] mst = prim(5, edges);
        long total = 0;
        for (int[] e : mst) {
            total += e[2];
        }
        // Each row is {tree vertex, new vertex, weight}, in the order the tree grew.
        System.out.println("prim -> " + Arrays.deepToString(mst) + " (total weight " + total + ")");
        System.out.println("prim(n = 4, edges [[0, 1, 5], [2, 3, 1]]) -> " + Arrays.deepToString(prim(4, new int[][] {{0, 1, 5}, {2, 3, 1}})) + " (a spanning forest: restarts at vertex 2)");
        // Edge case: no vertices.
        System.out.println("prim(n = 0) -> " + Arrays.deepToString(prim(0, new int[0][])));
        try {
            prim(2, new int[][] {{0, 3, 1}});
        } catch (IndexOutOfBoundsException e) {
            System.out.println("prim(edge {0, 3, 1}, n = 2) -> error: " + e.getMessage());
        }
    }
}
