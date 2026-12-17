package integration;

import algorithms.graphtraversal.bfs.BreadthFirstSearch;
import algorithms.graphtraversal.dfs.DepthFirstSearch;
import algorithms.shortestpath.dijkstra.Dijkstra;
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
 * Graph traversal + shortest path (+ the tutorial queue, which BFS runs on): BFS, DFS and
 * Dijkstra must agree on which vertices are reachable.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsGraphReachabilityTest {

    /** {@code count} random edges {u, v, w} with weights in [0, maxWeight). */
    private static int[][] randomEdges(Random random, int n, int count, int maxWeight) {
        int[][] edges = new int[count][];
        for (int i = 0; i < count; i++) {
            edges[i] = new int[] {random.nextInt(n), random.nextInt(n), random.nextInt(maxWeight)};
        }
        return edges;
    }

    @Test
    @DisplayName("BFS, DFS and Dijkstra reach the same vertex set on random graphs")
    void traversalsAndDijkstraAgreeOnReachability() {
        Random random = new Random(3);
        for (int trial = 0; trial < 40; trial++) {
            int n = 1 + random.nextInt(15);
            boolean directed = random.nextBoolean();
            int[][] edges = randomEdges(random, n, random.nextInt(2 * n), 10);
            int source = random.nextInt(n);

            List<Integer> bfs = BreadthFirstSearch.bfs(n, edges, directed, source);
            List<Integer> dfs = DepthFirstSearch.dfs(n, edges, directed, source);
            long[] dist = Dijkstra.dijkstra(n, edges, directed, source);
            Set<Integer> byDistance = new HashSet<>();
            for (int v = 0; v < n; v++) {
                if (dist[v] != -1) {
                    byDistance.add(v);
                }
            }

            assertEquals(new HashSet<>(bfs), new HashSet<>(dfs));
            assertEquals(byDistance, new HashSet<>(bfs));
            assertEquals(bfs.size(), new HashSet<>(bfs).size(), "BFS visits each vertex once");
            assertEquals(source, bfs.get(0));
            assertEquals(source, dfs.get(0));
        }
    }

    @Test
    @DisplayName("on an unweighted graph, BFS order is sorted by Dijkstra distance")
    void bfsVisitsInNonDecreasingDistance() {
        Random random = new Random(4);
        for (int trial = 0; trial < 20; trial++) {
            int n = 2 + random.nextInt(12);
            int[][] edges = new int[n + 3][];
            for (int i = 0; i < edges.length; i++) {
                edges[i] = new int[] {random.nextInt(n), random.nextInt(n)}; // weight 1
            }
            long[] dist = Dijkstra.dijkstra(n, edges, false, 0);
            List<Integer> order = BreadthFirstSearch.bfs(n, edges, false, 0);
            for (int i = 1; i < order.size(); i++) {
                long previous = dist[order.get(i - 1)];
                long current = dist[order.get(i)];
                assertTrue(previous <= current, "BFS order " + order);
            }
        }
    }
}
