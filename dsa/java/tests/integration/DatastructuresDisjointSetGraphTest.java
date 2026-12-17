package integration;

import datastructures.disjointset.DisjointSet;
import datastructures.graph.AdjacencyListGraph;
import datastructures.graph.AdjacencyMatrixGraph;
import datastructures.graph.Graph;
import datastructures.queue.CircularDeque;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Connected components two ways: union-find over the edge list, and breadth-first search over
 * the graph data structure (using the deque lesson as the BFS queue). Both representations of
 * the graph must give the same components.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class DatastructuresDisjointSetGraphTest {

    /** Components by BFS, each ascending, ordered by smallest vertex (same shape as groups()). */
    private static List<List<Integer>> bfsComponents(Graph g) {
        int n = g.vertexCount();
        boolean[] seen = new boolean[n];
        List<List<Integer>> components = new ArrayList<>();
        for (int start = 0; start < n; start++) {
            if (seen[start]) {
                continue;
            }
            List<Integer> component = new ArrayList<>();
            CircularDeque<Integer> queue = new CircularDeque<>();
            queue.pushBack(start);
            seen[start] = true;
            while (!queue.isEmpty()) {
                int u = queue.popFront();
                component.add(u);
                for (int v : g.neighbors(u)) {
                    if (!seen[v]) {
                        seen[v] = true;
                        queue.pushBack(v);
                    }
                }
            }
            component.sort(null);
            components.add(component);
        }
        return components;
    }

    @Test
    @DisplayName("union-find groups equal BFS components on both graph representations")
    void componentsAgree() {
        Random random = new Random(64);
        for (int round = 0; round < 100; round++) {
            int n = 1 + random.nextInt(30);
            Graph list = new AdjacencyListGraph(n, false);
            Graph matrix = new AdjacencyMatrixGraph(n, false);
            DisjointSet sets = new DisjointSet(n);
            for (int e = random.nextInt(n + 5); e > 0; e--) {
                int u = random.nextInt(n);
                int v = random.nextInt(n);
                if (u != v) {
                    list.addEdge(u, v);
                    matrix.addEdge(u, v);
                    sets.union(u, v);
                }
            }
            assertEquals(list.edges(), matrix.edges());
            List<List<Integer>> components = bfsComponents(list);
            assertEquals(sets.groups(), components);
            assertEquals(components, bfsComponents(matrix));
            assertEquals(sets.count(), components.size());
        }
    }
}
