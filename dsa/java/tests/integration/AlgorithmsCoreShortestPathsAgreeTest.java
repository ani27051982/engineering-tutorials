package integration;

import algorithms.graphtraversal.bfs.BreadthFirstSearch;
import algorithms.shortestpath.astar.AStar;
import algorithms.shortestpath.bellmanford.BellmanFord;
import algorithms.shortestpath.dijkstra.Dijkstra;
import algorithms.shortestpath.floydwarshall.FloydWarshall;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The four shortest-path lessons on the same graphs: Bellman-Ford agrees with Dijkstra on
 * non-negative weights, row {@code s} of Floyd-Warshall agrees with both, Bellman-Ford agrees
 * with Floyd-Warshall on graphs with negative edges but no negative cycle, and A* on a grid
 * agrees with Dijkstra on the same grid turned into a graph.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsCoreShortestPathsAgreeTest {

    private static int[][] randomEdges(Random random, int n, int count, int minWeight, int maxWeight) {
        int[][] edges = new int[count][];
        for (int i = 0; i < count; i++) {
            edges[i] = new int[] {random.nextInt(n), random.nextInt(n), minWeight + random.nextInt(maxWeight - minWeight + 1)};
        }
        return edges;
    }

    /** Dijkstra's -1 for "unreachable" as Bellman-Ford's null. */
    private static List<Long> withNulls(long[] distances) {
        List<Long> out = new ArrayList<>();
        for (long d : distances) {
            out.add(d == -1 ? null : d);
        }
        return out;
    }

    @Test
    @DisplayName("non-negative weights: Bellman-Ford == Dijkstra == Floyd-Warshall row s")
    void allThreeAgreeOnNonNegativeGraphs() {
        Random random = new Random(1);
        for (int trial = 0; trial < 150; trial++) {
            int n = 1 + random.nextInt(12);
            boolean directed = random.nextBoolean();
            int[][] edges = randomEdges(random, n, random.nextInt(3 * n), 0, 20);
            Long[][] all = FloydWarshall.floydWarshall(n, edges, directed);
            for (int s = 0; s < n; s++) {
                List<Long> dijkstra = withNulls(Dijkstra.dijkstra(n, edges, directed, s));
                assertEquals(dijkstra, BellmanFord.bellmanFord(n, edges, directed, s), "bellman-ford, trial " + trial);
                assertEquals(dijkstra, Arrays.asList(all[s]), "floyd-warshall row " + s + ", trial " + trial);
            }
        }
    }

    @Test
    @DisplayName("negative edges, no negative cycle: Bellman-Ford == Floyd-Warshall row s")
    void bellmanFordAgreesWithFloydWarshallOnNegativeEdges() {
        Random random = new Random(2);
        int checked = 0;
        for (int trial = 0; trial < 300; trial++) {
            int n = 1 + random.nextInt(8);
            int[][] edges = randomEdges(random, n, random.nextInt(2 * n), -3, 10);
            Long[][] all;
            try {
                all = FloydWarshall.floydWarshall(n, edges, true);
            } catch (IllegalArgumentException negativeCycle) {
                continue; // only graphs without negative cycles have shortest paths
            }
            for (int s = 0; s < n; s++) {
                assertEquals(Arrays.asList(all[s]), BellmanFord.bellmanFord(n, edges, true, s), "trial " + trial);
            }
            checked++;
        }
        assertTrue(checked > 100, "enough graphs without negative cycles: " + checked);
    }

    @Test
    @DisplayName("A* on random grids == Dijkstra on the grid graph == BFS levels")
    void astarAgreesWithDijkstraOnGrids() {
        Random random = new Random(3);
        for (int trial = 0; trial < 100; trial++) {
            int rows = 1 + random.nextInt(8);
            int cols = 1 + random.nextInt(8);
            String[] grid = new String[rows];
            for (int r = 0; r < rows; r++) {
                StringBuilder row = new StringBuilder();
                for (int c = 0; c < cols; c++) {
                    row.append(random.nextInt(10) < 3 ? '#' : '.');
                }
                grid[r] = row.toString();
            }
            List<int[]> edgeList = new ArrayList<>();
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (grid[r].charAt(c) == '#') {
                        continue;
                    }
                    if (r + 1 < rows && grid[r + 1].charAt(c) == '.') {
                        edgeList.add(new int[] {r * cols + c, (r + 1) * cols + c});
                    }
                    if (c + 1 < cols && grid[r].charAt(c + 1) == '.') {
                        edgeList.add(new int[] {r * cols + c, r * cols + c + 1});
                    }
                }
            }
            int[][] edges = edgeList.toArray(new int[0][]);
            int[] start = {random.nextInt(rows), random.nextInt(cols)};
            int[] goal = {random.nextInt(rows), random.nextInt(cols)};
            int startId = start[0] * cols + start[1];
            int goalId = goal[0] * cols + goal[1];
            boolean wall = grid[start[0]].charAt(start[1]) == '#' || grid[goal[0]].charAt(goal[1]) == '#';
            long expected = wall ? -1 : Dijkstra.dijkstra(rows * cols, edges, false, startId)[goalId];
            assertEquals(expected, AStar.astarGrid(grid, start, goal), "trial " + trial + " " + String.join("/", grid));
            if (!wall) {
                boolean reachable = BreadthFirstSearch.bfs(rows * cols, edges, false, startId).contains(goalId);
                assertEquals(reachable, expected != -1, "BFS reachability, trial " + trial);
            }
        }
    }
}
