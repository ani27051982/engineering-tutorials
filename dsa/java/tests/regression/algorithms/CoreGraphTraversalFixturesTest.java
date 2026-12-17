package regression.algorithms;

import algorithms.graphtraversal.bfs.BreadthFirstSearch;
import algorithms.graphtraversal.bipartitecheck.BipartiteCheck;
import algorithms.graphtraversal.connectedcomponents.ConnectedComponents;
import algorithms.graphtraversal.cycledetection.CycleDetection;
import algorithms.graphtraversal.dfs.DepthFirstSearch;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.function.Consumer;
import java.util.stream.Stream;

import static regression.algorithms.CoreFixtureSupport.expectResultOrError;
import static regression.support.Fixtures.intMatrix;

/**
 * Replays {@code algorithms/graphtraversal.json}: BFS/DFS orders, cycle detection, connected
 * components and bipartite checks, all on plain inputs (n, edges, directed, source). Replaces the
 * {@code traversal} part of the old {@code graph.json} test.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreGraphTraversalFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/graphtraversal.json");

    private static Stream<DynamicTest> cases(String key, Consumer<JsonNode> check) {
        return Fixtures.each(DOC.get(key)).map(c ->
                DynamicTest.dynamicTest(key + ": " + c.get("name").asText(), () -> check.accept(c)));
    }

    @TestFactory
    Stream<DynamicTest> traversal() {
        return cases("traversal", c -> {
            int n = c.get("n").asInt();
            int[][] edges = intMatrix(c.get("edges"));
            boolean directed = c.get("directed").asBoolean();
            int source = c.get("source").asInt();
            expectResultOrError(c.get("bfs"), () -> BreadthFirstSearch.bfs(n, edges, directed, source), "bfs");
            expectResultOrError(c.get("dfs"), () -> DepthFirstSearch.dfs(n, edges, directed, source), "dfs");
        });
    }

    @TestFactory
    Stream<DynamicTest> cycleDetection() {
        return cases("cycle_detection", c -> expectResultOrError(c.get("expected"),
                () -> CycleDetection.hasCycle(c.get("n").asInt(), intMatrix(c.get("edges")), c.get("directed").asBoolean()),
                "has_cycle"));
    }

    @TestFactory
    Stream<DynamicTest> connectedComponents() {
        return cases("connected_components", c -> expectResultOrError(c.get("expected"),
                () -> ConnectedComponents.connectedComponents(c.get("n").asInt(), intMatrix(c.get("edges"))),
                "connected_components"));
    }

    @TestFactory
    Stream<DynamicTest> bipartite() {
        return cases("bipartite", c -> {
            int n = c.get("n").asInt();
            int[][] edges = intMatrix(c.get("edges"));
            expectResultOrError(c.get("expected"), () -> BipartiteCheck.isBipartite(n, edges), "is_bipartite");
            expectResultOrError(c.get("coloring"), () -> BipartiteCheck.bipartiteColoring(n, edges), "bipartite_coloring");
        });
    }
}
