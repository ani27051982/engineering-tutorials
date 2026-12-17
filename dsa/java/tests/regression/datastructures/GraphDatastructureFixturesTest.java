package regression.datastructures;

import com.fasterxml.jackson.databind.JsonNode;
import datastructures.graph.AdjacencyListGraph;
import datastructures.graph.AdjacencyMatrixGraph;
import datastructures.graph.Graph;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/graph.json} against BOTH graph representations. (Named apart from
 * {@code regression.algorithms.GraphFixturesTest}, which covers the graph algorithms.)
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GraphDatastructureFixturesTest {

    @TestFactory
    Stream<DynamicTest> adjacencyListScripts() {
        return DsFixtureScripts.scripts("graph", "cases",
                args -> ops(new AdjacencyListGraph(args.get(0).asInt(), args.get(1).asBoolean())));
    }

    @TestFactory
    Stream<DynamicTest> adjacencyMatrixScripts() {
        return DsFixtureScripts.scripts("graph", "cases",
                args -> ops(new AdjacencyMatrixGraph(args.get(0).asInt(), args.get(1).asBoolean())));
    }

    private static Map<String, Function<JsonNode, Object>> ops(Graph g) {
        return Map.of(
                "add_edge", op -> g.addEdge(op.get(1).asInt(), op.get(2).asInt()),
                "remove_edge", op -> g.removeEdge(op.get(1).asInt(), op.get(2).asInt()),
                "has_edge", op -> g.hasEdge(op.get(1).asInt(), op.get(2).asInt()),
                "neighbors", op -> g.neighbors(op.get(1).asInt()),
                "degree", op -> g.degree(op.get(1).asInt()),
                "in_degree", op -> g.inDegree(op.get(1).asInt()),
                "edges", op -> g.edges(),
                "vertex_count", op -> g.vertexCount(),
                "edge_count", op -> g.edgeCount());
    }
}
