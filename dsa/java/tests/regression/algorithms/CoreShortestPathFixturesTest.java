package regression.algorithms;

import algorithms.shortestpath.astar.AStar;
import algorithms.shortestpath.bellmanford.BellmanFord;
import algorithms.shortestpath.dijkstra.Dijkstra;
import algorithms.shortestpath.floydwarshall.FloydWarshall;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.function.Consumer;
import java.util.stream.Stream;

import static regression.algorithms.CoreFixtureSupport.expectResultOrError;
import static regression.support.Fixtures.intArray;
import static regression.support.Fixtures.intMatrix;

/**
 * Replays {@code algorithms/shortestpath.json}: Dijkstra (-1 = unreachable), Bellman-Ford and
 * Floyd-Warshall ({@code null} = unreachable) and A* on grids. Replaces the
 * {@code shortest_path} part of the old {@code graph.json} test.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreShortestPathFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/shortestpath.json");

    private static Stream<DynamicTest> cases(String key, Consumer<JsonNode> check) {
        return Fixtures.each(DOC.get(key)).map(c ->
                DynamicTest.dynamicTest(key + ": " + c.get("name").asText(), () -> check.accept(c)));
    }

    @TestFactory
    Stream<DynamicTest> dijkstra() {
        return cases("dijkstra", c -> expectResultOrError(c.get("distances"), () -> Dijkstra.dijkstra(c.get("n").asInt(),
                intMatrix(c.get("edges")), c.get("directed").asBoolean(), c.get("source").asInt()), "dijkstra"));
    }

    @TestFactory
    Stream<DynamicTest> bellmanFord() {
        return cases("bellman_ford", c -> expectResultOrError(c.get("distances"), () -> BellmanFord.bellmanFord(c.get("n").asInt(),
                intMatrix(c.get("edges")), c.get("directed").asBoolean(), c.get("source").asInt()), "bellman_ford"));
    }

    @TestFactory
    Stream<DynamicTest> floydWarshall() {
        return cases("floyd_warshall", c -> expectResultOrError(c.get("expected"), () -> FloydWarshall.floydWarshall(
                c.get("n").asInt(), intMatrix(c.get("edges")), c.get("directed").asBoolean()), "floyd_warshall"));
    }

    @TestFactory
    Stream<DynamicTest> astar() {
        return cases("astar", c -> {
            String[] grid = Fixtures.each(c.get("grid")).map(JsonNode::asText).toArray(String[]::new);
            expectResultOrError(c.get("expected"),
                    () -> AStar.astarGrid(grid, intArray(c.get("start")), intArray(c.get("goal"))), "astar_grid");
        });
    }
}
