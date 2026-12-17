package integration;

import algorithms.graphtraversal.bfs.BreadthFirstSearch;
import algorithms.graphtraversal.bipartitecheck.BipartiteCheck;
import algorithms.graphtraversal.connectedcomponents.ConnectedComponents;
import algorithms.graphtraversal.cycledetection.CycleDetection;
import algorithms.shortestpath.dijkstra.Dijkstra;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The graph traversal lessons on the same random undirected graphs: each connected component is
 * exactly a BFS reachable set; an acyclic graph (a forest) is always bipartite; a bipartite
 * colouring gives the two ends of every edge different colours, and its colours match the parity
 * of BFS distances (unweighted Dijkstra) from each component's smallest vertex.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsCoreGraphTraversalTest {

    @Test
    @DisplayName("components, cycle check, bipartite colouring and BFS distances are consistent")
    void traversalLessonsAgree() {
        Random random = new Random(13);
        for (int trial = 0; trial < 300; trial++) {
            int n = 1 + random.nextInt(12);
            int m = random.nextInt(n + 3);
            int[][] edges = new int[m][];
            for (int i = 0; i < m; i++) {
                edges[i] = new int[] {random.nextInt(n), random.nextInt(n)};
            }
            String context = "trial " + trial;

            List<List<Integer>> components = ConnectedComponents.connectedComponents(n, edges);
            for (List<Integer> component : components) {
                List<Integer> reached = new ArrayList<>(BreadthFirstSearch.bfs(n, edges, false, component.get(0)));
                reached.sort(null);
                assertEquals(component, reached, context);
            }

            boolean cyclic = CycleDetection.hasCycle(n, edges, false);
            boolean bipartite = BipartiteCheck.isBipartite(n, edges);
            if (!cyclic) {
                assertTrue(bipartite, context + ": a forest is always bipartite");
                assertEquals(n - components.size(), m, context + ": a forest has n - components edges");
            }
            if (bipartite) {
                int[] colour = BipartiteCheck.bipartiteColoring(n, edges);
                for (int[] e : edges) {
                    assertTrue(colour[e[0]] != colour[e[1]], context + ": edge with equal colours");
                }
                for (List<Integer> component : components) {
                    long[] dist = Dijkstra.dijkstra(n, edges, false, component.get(0));
                    for (int v : component) {
                        assertEquals(dist[v] % 2, colour[v], context + ": colour = parity of distance");
                    }
                }
            }
        }
    }
}
