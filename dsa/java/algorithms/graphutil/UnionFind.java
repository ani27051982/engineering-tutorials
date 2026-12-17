package algorithms.graphutil;

/**
 * Union-find (disjoint-set forest) with union by rank and path compression, as used by
 * Kruskal's algorithm. Support code, not a lesson; the data structure itself is taught in
 * {@code datastructures/disjointset}.
 *
 * <p>Each set is a tree whose root is its representative. Union by rank hangs the shallower
 * tree under the deeper one, and path compression points every vertex on a {@code find} path
 * straight at the root. Together they make each operation O(α(n)) amortised, where α is the
 * inverse Ackermann function (at most 4 for any input that fits in memory).
 *
 * @author Animesh Kumar Dubey
 */
public final class UnionFind {

    /** {@code parent[x] == x} exactly for the roots. */
    private final int[] parent;
    /** Upper bound on the height of the tree rooted at x (only meaningful for roots). */
    private final int[] rank;

    /**
     * Creates {@code n} singleton sets {@code {0}, {1}, ..., {n-1}}. O(n).
     *
     * @param n number of elements, {@code >= 0}
     * @throws IllegalArgumentException if {@code n} is negative
     */
    public UnionFind(int n) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be >= 0, got " + n);
        }
        parent = new int[n];
        rank = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
    }

    /**
     * Returns the representative (root) of {@code x}'s set, compressing the path on the way.
     * O(α(n)) amortised.
     *
     * @param x an element in {@code [0, n)}
     * @return the root of the set containing {@code x}
     * @throws IndexOutOfBoundsException if {@code x} is not an element
     */
    public int find(int x) {
        int root = x;
        while (parent[root] != root) {
            root = parent[root];
        }
        while (parent[x] != root) { // second pass: point every vertex on the path at the root
            int next = parent[x];
            parent[x] = root;
            x = next;
        }
        return root;
    }

    /**
     * Merges the sets of {@code a} and {@code b}. O(α(n)) amortised.
     *
     * @param a an element
     * @param b an element
     * @return {@code true} if they were in different sets (a merge happened), {@code false} if
     *         they already shared a set; Kruskal accepts an edge exactly when this is true
     * @throws IndexOutOfBoundsException if {@code a} or {@code b} is not an element
     */
    public boolean union(int a, int b) {
        int rootA = find(a);
        int rootB = find(b);
        if (rootA == rootB) {
            return false;
        }
        if (rank[rootA] < rank[rootB]) { // hang the shallower tree under the deeper one
            int swap = rootA;
            rootA = rootB;
            rootB = swap;
        }
        parent[rootB] = rootA;
        if (rank[rootA] == rank[rootB]) {
            rank[rootA]++;
        }
        return true;
    }
}
