package integration;

import algorithms.graph.Graph;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Graph + queue: BFS (which runs on the tutorial CircularQueue), DFS and Dijkstra must agree
 * on which vertices are reachable.
 */
@Tag("integration")
class GraphReachabilityIntegrationTest {

    @Test
    @DisplayName("BFS, DFS and Dijkstra reach the same vertex set on random graphs")
    void traversalsAndDijkstraAgreeOnReachability() {
        Random random = new Random(3);
        for (int trial = 0; trial < 40; trial++) {
            int n = 1 + random.nextInt(15);
            boolean directed = random.nextBoolean();
            Graph g = new Graph(n, directed);
            int edges = random.nextInt(2 * n);
            for (int i = 0; i < edges; i++) {
                g.addEdge(random.nextInt(n), random.nextInt(n), random.nextInt(10));
            }
            int source = random.nextInt(n);

            List<Integer> bfs = g.bfs(source);
            List<Integer> dfs = g.dfs(source);
            long[] dist = g.dijkstra(source);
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
            Graph g = new Graph(n, false);
            for (int i = 0; i < n + 3; i++) {
                g.addEdge(random.nextInt(n), random.nextInt(n));
            }
            long[] dist = g.dijkstra(0);
            List<Integer> order = g.bfs(0);
            for (int i = 1; i < order.size(); i++) {
                long previous = dist[order.get(i - 1)];
                long current = dist[order.get(i)];
                assertEquals(true, previous <= current, "BFS order " + order);
            }
        }
    }
}
