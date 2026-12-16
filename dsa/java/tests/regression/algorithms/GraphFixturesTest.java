package regression.algorithms;

import algorithms.graphordering.topologicalsortkahn.TopologicalSortKahn;
import algorithms.graphtraversal.bfs.BreadthFirstSearch;
import algorithms.graphtraversal.dfs.DepthFirstSearch;
import algorithms.shortestpath.dijkstra.Dijkstra;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.stream.Stream;

import static regression.support.Fixtures.assertJsonEquals;
import static regression.support.Fixtures.intMatrix;

/**
 * Replays {@code algorithms/graph.json}: BFS and DFS orders, Dijkstra distances and Kahn's
 * topological order, all on plain inputs (n, edges, directed, source).
 */
@Tag("regression")
class GraphFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/graph.json");

    @TestFactory
    Stream<DynamicTest> traversal() {
        return Fixtures.each(DOC.get("traversal")).map(c -> DynamicTest.dynamicTest("traversal: " + c.get("name").asText(), () -> {
            int n = c.get("n").asInt();
            int[][] edges = intMatrix(c.get("edges"));
            boolean directed = c.get("directed").asBoolean();
            int source = c.get("source").asInt();
            assertJsonEquals(c.get("bfs"), BreadthFirstSearch.bfs(n, edges, directed, source), "bfs");
            assertJsonEquals(c.get("dfs"), DepthFirstSearch.dfs(n, edges, directed, source), "dfs");
        }));
    }

    @TestFactory
    Stream<DynamicTest> shortestPath() {
        return Fixtures.each(DOC.get("shortest_path")).map(c -> DynamicTest.dynamicTest("dijkstra: " + c.get("name").asText(), () ->
                assertJsonEquals(c.get("distances"), Dijkstra.dijkstra(c.get("n").asInt(), intMatrix(c.get("edges")),
                        c.get("directed").asBoolean(), c.get("source").asInt()), "distances")));
    }

    @TestFactory
    Stream<DynamicTest> topological() {
        return Fixtures.each(DOC.get("topological")).map(c -> DynamicTest.dynamicTest("topological: " + c.get("name").asText(), () ->
                assertJsonEquals(c.get("order"),
                        TopologicalSortKahn.topologicalSort(c.get("n").asInt(), intMatrix(c.get("edges"))), "order")));
    }
}
