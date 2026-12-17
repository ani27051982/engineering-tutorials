package regression.algorithms;

import algorithms.graphordering.kosaraju.Kosaraju;
import algorithms.graphordering.tarjan.Tarjan;
import algorithms.graphordering.topologicalsortdfs.TopologicalSortDfs;
import algorithms.graphordering.topologicalsortkahn.TopologicalSortKahn;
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
 * Replays {@code algorithms/graphordering.json}: both topological sorts (Kahn, DFS) and both
 * strongly connected component algorithms (Kosaraju, Tarjan; output in canonical form).
 * Replaces the {@code topological} part of the old {@code graph.json} test.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreGraphOrderingFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/graphordering.json");

    private static Stream<DynamicTest> cases(String key, Consumer<JsonNode> check) {
        return Fixtures.each(DOC.get(key)).map(c ->
                DynamicTest.dynamicTest(key + ": " + c.get("name").asText(), () -> check.accept(c)));
    }

    @TestFactory
    Stream<DynamicTest> topological() {
        return cases("topological", c -> {
            int n = c.get("n").asInt();
            int[][] edges = intMatrix(c.get("edges"));
            expectResultOrError(c.get("kahn"), () -> TopologicalSortKahn.topologicalSort(n, edges), "kahn");
            expectResultOrError(c.get("dfs"), () -> TopologicalSortDfs.topologicalSortDfs(n, edges), "dfs");
        });
    }

    @TestFactory
    Stream<DynamicTest> stronglyConnectedComponents() {
        return cases("strongly_connected_components", c -> {
            int n = c.get("n").asInt();
            int[][] edges = intMatrix(c.get("edges"));
            expectResultOrError(c.get("expected"), () -> Kosaraju.kosaraju(n, edges), "kosaraju");
            expectResultOrError(c.get("expected"), () -> Tarjan.tarjan(n, edges), "tarjan");
        });
    }
}
