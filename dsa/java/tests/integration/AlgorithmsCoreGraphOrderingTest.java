package integration;

import algorithms.graphordering.kosaraju.Kosaraju;
import algorithms.graphordering.tarjan.Tarjan;
import algorithms.graphordering.topologicalsortdfs.TopologicalSortDfs;
import algorithms.graphordering.topologicalsortkahn.TopologicalSortKahn;
import algorithms.graphtraversal.cycledetection.CycleDetection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Graph ordering + cycle detection on random directed graphs: Kosaraju and Tarjan find the same
 * strongly connected components; both topological sorts return valid orders exactly when the
 * graph is acyclic (cycle detection agrees), and a graph is acyclic exactly when every SCC is a
 * singleton without a self-loop.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsCoreGraphOrderingTest {

    private static int[][] randomDirectedEdges(Random random, int n) {
        int m = n == 0 ? 0 : random.nextInt(2 * n + 1);
        int[][] edges = new int[m][];
        for (int i = 0; i < m; i++) {
            int u = random.nextInt(n);
            int v = random.nextInt(n);
            if (random.nextInt(4) != 0 && u > v) { // mostly "forward" edges, so many DAGs appear
                int t = u;
                u = v;
                v = t;
            }
            edges[i] = new int[] {u, v};
        }
        return edges;
    }

    private static void assertValidTopologicalOrder(int n, int[][] edges, List<Integer> order, String context) {
        assertEquals(n, order.size(), context);
        assertEquals(n, new HashSet<>(order).size(), context + ": every vertex once");
        int[] position = new int[n];
        for (int i = 0; i < n; i++) {
            position[order.get(i)] = i;
        }
        for (int[] e : edges) {
            assertTrue(position[e[0]] < position[e[1]], context + ": edge " + e[0] + "->" + e[1] + " points backwards");
        }
    }

    @Test
    @DisplayName("Kosaraju and Tarjan find the same strongly connected components")
    void kosarajuAndTarjanAgree() {
        Random random = new Random(8);
        for (int trial = 0; trial < 300; trial++) {
            int n = random.nextInt(14);
            int[][] edges = randomDirectedEdges(random, n);
            assertEquals(Kosaraju.kosaraju(n, edges), Tarjan.tarjan(n, edges), "trial " + trial);
        }
    }

    @Test
    @DisplayName("both topological sorts are valid exactly on acyclic graphs")
    void bothTopologicalSortsGiveValidOrders() {
        Random random = new Random(9);
        int dags = 0;
        for (int trial = 0; trial < 300; trial++) {
            int n = 1 + random.nextInt(12);
            int[][] edges = randomDirectedEdges(random, n);
            boolean cyclic = CycleDetection.hasCycle(n, edges, true);
            List<Integer> kahn = TopologicalSortKahn.topologicalSort(n, edges);
            List<Integer> dfs = TopologicalSortDfs.topologicalSortDfs(n, edges);
            String context = "trial " + trial;
            if (cyclic) {
                assertEquals(List.of(), kahn, context);
                assertEquals(List.of(), dfs, context);
            } else {
                dags++;
                assertValidTopologicalOrder(n, edges, kahn, context + " kahn");
                assertValidTopologicalOrder(n, edges, dfs, context + " dfs");
            }
            Set<Integer> selfLoops = new HashSet<>();
            for (int[] e : edges) {
                if (e[0] == e[1]) {
                    selfLoops.add(e[0]);
                }
            }
            boolean allSingletons = Tarjan.tarjan(n, edges).stream().allMatch(c -> c.size() == 1);
            assertEquals(!cyclic, allSingletons && selfLoops.isEmpty(), context + ": acyclic iff trivial SCCs");
        }
        assertTrue(dags > 50, "the generator should produce plenty of DAGs: " + dags);
    }
}
