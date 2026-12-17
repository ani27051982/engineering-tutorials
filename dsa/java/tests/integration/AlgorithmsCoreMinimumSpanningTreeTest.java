package integration;

import algorithms.graphtraversal.connectedcomponents.ConnectedComponents;
import algorithms.graphutil.UnionFind;
import algorithms.minimumspanningtree.kruskal.Kruskal;
import algorithms.minimumspanningtree.prim.Prim;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Minimum spanning tree + connected components: Kruskal and Prim must find forests of the same
 * total weight, both with {@code n - components} edges (components counted by the
 * connected-components lesson), both acyclic, and no lighter than a brute-force check over every
 * spanning forest of small graphs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsCoreMinimumSpanningTreeTest {

    private static long total(int[][] tree) {
        return Arrays.stream(tree).mapToLong(e -> e[2]).sum();
    }

    private static void assertForest(int n, int[][] tree, String context) {
        UnionFind sets = new UnionFind(n);
        for (int[] e : tree) {
            assertTrue(sets.union(e[0], e[1]), context + ": edge " + Arrays.toString(e) + " closes a cycle");
        }
    }

    @Test
    @DisplayName("Kruskal and Prim agree on total weight and edge count on random graphs")
    void kruskalAndPrimAgree() {
        Random random = new Random(55);
        for (int trial = 0; trial < 300; trial++) {
            int n = random.nextInt(15);
            int m = n == 0 ? 0 : random.nextInt(3 * n);
            int[][] edges = new int[m][];
            for (int i = 0; i < m; i++) {
                edges[i] = new int[] {random.nextInt(n), random.nextInt(n), random.nextInt(11) - 3}; // ties and negatives
            }
            int[][] kruskal = Kruskal.kruskal(n, edges);
            int[][] prim = Prim.prim(n, edges);
            int components = ConnectedComponents.connectedComponents(n, edges).size();
            String context = "trial " + trial;
            assertEquals(total(kruskal), total(prim), context);
            assertEquals(n - components, kruskal.length, context);
            assertEquals(n - components, prim.length, context);
            assertForest(n, kruskal, context);
            assertForest(n, prim, context);
        }
    }

    @Test
    @DisplayName("on small graphs no spanning forest is lighter than Kruskal's (brute force)")
    void kruskalIsMinimalByBruteForce() {
        Random random = new Random(56);
        for (int trial = 0; trial < 60; trial++) {
            int n = 1 + random.nextInt(5);
            int m = random.nextInt(9);
            int[][] edges = new int[m][];
            for (int i = 0; i < m; i++) {
                edges[i] = new int[] {random.nextInt(n), random.nextInt(n), random.nextInt(9) - 2};
            }
            int[][] kruskal = Kruskal.kruskal(n, edges);
            long best = Long.MAX_VALUE;
            for (int mask = 0; mask < (1 << m); mask++) { // every subset of edges
                if (Integer.bitCount(mask) != kruskal.length) {
                    continue;
                }
                UnionFind sets = new UnionFind(n);
                long weight = 0;
                boolean acyclic = true;
                for (int i = 0; i < m && acyclic; i++) {
                    if ((mask & (1 << i)) != 0) {
                        acyclic = sets.union(edges[i][0], edges[i][1]);
                        weight += edges[i][2];
                    }
                }
                if (acyclic) { // an acyclic set of n - components edges is a spanning forest
                    best = Math.min(best, weight);
                }
            }
            assertEquals(best, total(kruskal), "trial " + trial + " " + Arrays.deepToString(edges));
        }
    }
}
