package datastructures.disjointset;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Disjoint sets (union-find) over the elements {@code 0..n-1}: start with n singleton sets,
 * merge sets with {@link #union}, and ask which set an element is in with {@link #find}.
 *
 * <p>Each set is a tree stored in a {@code parent} array; the root is the set's representative
 * ({@code parent[root] == root}). Two tricks make the trees almost flat:
 * <ul>
 *   <li><b>Union by rank</b>: {@code rank} is an upper bound on a tree's height; the root of the
 *       lower-rank tree is hung under the other root, so heights grow only when two equal ranks
 *       meet (then the FIRST argument's root wins and its rank goes up by one). That alone keeps
 *       every tree's height O(log n).</li>
 *   <li><b>Path compression</b>: {@code find} points every node it passes straight at the root,
 *       so the next lookup is one step. It changes heights but never which node is the root,
 *       so ranks become upper bounds rather than exact heights, which is all union needs.</li>
 * </ul>
 * Together they give O(α(n)) amortised time per operation, where α is the inverse Ackermann
 * function (at most 4 for any n that fits in memory).
 *
 * <p>Invariants: following {@code parent} from any element reaches a root; {@code size[r]} is
 * the number of elements in root r's set (meaningful only at roots); {@code sets} counts roots.
 *
 * <p>Complexity: find, union, connected, sizeOf O(α(n)) amortised; count O(1); groups
 * O(n α(n)) (elements are visited in order, so nothing is sorted). Space O(n).
 *
 * @author Animesh Kumar Dubey
 */
public final class DisjointSet {

    private final int[] parent;
    private final int[] rank;
    private final int[] size;
    private int sets;

    /**
     * Creates {@code n} singleton sets {0}, {1}, ..., {n-1}. O(n).
     *
     * @param n number of elements, {@code n >= 0}
     * @throws IllegalArgumentException if {@code n < 0}
     */
    public DisjointSet(int n) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be >= 0, got " + n);
        }
        parent = new int[n];
        rank = new int[n];
        size = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            size[i] = 1;
        }
        sets = n;
    }

    /**
     * The representative (root) of {@code x}'s set, compressing the path on the way. Iterative
     * two-pass version: first find the root, then repoint every node on the path at it (no
     * recursion, so no stack overflow on a long chain). O(α(n)) amortised.
     *
     * @param x an element
     * @return the root of its set
     * @throws IndexOutOfBoundsException if {@code x} is not in {@code 0..n-1}
     */
    public int find(int x) {
        Objects.checkIndex(x, parent.length);
        int root = x;
        while (parent[root] != root) {
            root = parent[root];
        }
        while (parent[x] != root) {
            int next = parent[x];
            parent[x] = root;
            x = next;
        }
        return root;
    }

    /**
     * Merges the sets of {@code a} and {@code b} by rank: the lower-rank root goes under the
     * higher-rank root; on a tie {@code b}'s root goes under {@code a}'s root, whose rank grows
     * by one (only then can the height grow). O(α(n)) amortised.
     *
     * @param a an element
     * @param b an element
     * @return {@code true} if two sets were merged, {@code false} if they were already one
     * @throws IndexOutOfBoundsException if an element is out of range
     */
    public boolean union(int a, int b) {
        int ra = find(a);
        int rb = find(b);
        if (ra == rb) {
            return false; // same set: nothing changes, the count stays
        }
        if (rank[ra] < rank[rb]) {
            attach(ra, rb);
        } else if (rank[ra] > rank[rb]) {
            attach(rb, ra);
        } else {
            attach(rb, ra); // tie: the FIRST argument's root stays the root
            rank[ra]++;
        }
        sets--;
        return true;
    }

    private void attach(int child, int newParent) {
        parent[child] = newParent;
        size[newParent] += size[child];
    }

    /**
     * Whether {@code a} and {@code b} are in the same set. O(α(n)) amortised.
     *
     * @param a an element
     * @param b an element
     * @return {@code true} if they share a root
     * @throws IndexOutOfBoundsException if an element is out of range
     */
    public boolean connected(int a, int b) {
        return find(a) == find(b);
    }

    /**
     * Number of disjoint sets. O(1).
     *
     * @return the set count
     */
    public int count() {
        return sets;
    }

    /**
     * Number of elements in {@code x}'s set. O(α(n)) amortised.
     *
     * @param x an element
     * @return the size of its set
     * @throws IndexOutOfBoundsException if {@code x} is out of range
     */
    public int sizeOf(int x) {
        return size[find(x)];
    }

    /**
     * Every set as an ascending list, the sets ordered by their smallest element. Visiting the
     * elements in increasing order produces exactly that order with no sorting. O(n α(n)).
     *
     * @return a new list of sets
     */
    public List<List<Integer>> groups() {
        List<List<Integer>> out = new ArrayList<>(sets);
        int[] groupOfRoot = new int[parent.length];
        Arrays.fill(groupOfRoot, -1);
        for (int x = 0; x < parent.length; x++) {
            int root = find(x);
            if (groupOfRoot[root] < 0) {
                groupOfRoot[root] = out.size(); // first time we meet this set: x is its minimum
                out.add(new ArrayList<>());
            }
            out.get(groupOfRoot[root]).add(x);
        }
        return out;
    }

    /**
     * Demo of the disjoint set (union-find): unions, connectivity queries, set sizes and groups,
     * a redundant union and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.disjointset.DisjointSet}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Disjoint set ==");
        DisjointSet s = new DisjointSet(6);
        System.out.println("new DisjointSet(6) -> " + s.count() + " sets " + s.groups());
        System.out.println("union(0, 1) -> " + s.union(0, 1));
        System.out.println("union(3, 4) -> " + s.union(3, 4));
        System.out.println("union(1, 2) -> " + s.union(1, 2) + ", groups " + s.groups());
        System.out.println("connected(0, 2) -> " + s.connected(0, 2) + ", connected(0, 3) -> " + s.connected(0, 3));
        System.out.println("sizeOf(2) -> " + s.sizeOf(2) + ", count -> " + s.count());
        // Edge case: joining two elements that are already together changes nothing. Kruskal's
        // algorithm relies on this "false" to reject an edge that would close a cycle.
        System.out.println("union(2, 0) -> " + s.union(2, 0) + " (already in the same set)");
        System.out.println("find(2) == find(0) -> " + (s.find(2) == s.find(0)));
        try {
            s.find(6);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("find(6) -> error: " + e.getMessage());
        }
    }
}
