package regression.algorithms;

import algorithms.graphutil.UnionFind;
import algorithms.minimumspanningtree.kruskal.Kruskal;
import algorithms.minimumspanningtree.prim.Prim;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static regression.algorithms.CoreFixtureSupport.expectResultOrError;
import static regression.algorithms.CoreFixtureSupport.isError;
import static regression.support.Fixtures.assertJsonEquals;
import static regression.support.Fixtures.intMatrix;

/**
 * Replays {@code algorithms/minimumspanningtree.json}. Kruskal must match {@code kruskal_edges}
 * exactly (order and orientation). Prim must match the total weight and edge count, be acyclic,
 * and, when the MST is unique, match {@code normalised_edges}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreMinimumSpanningTreeFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/minimumspanningtree.json");

    /** {@code [min(u,v), max(u,v), w]} per edge, sorted lexicographically. */
    private static List<List<Integer>> normalise(int[][] tree) {
        List<List<Integer>> out = new ArrayList<>();
        for (int[] e : tree) {
            out.add(List.of(Math.min(e[0], e[1]), Math.max(e[0], e[1]), e[2]));
        }
        out.sort(Comparator.<List<Integer>>comparingInt(e -> e.get(0)).thenComparingInt(e -> e.get(1))
                .thenComparingInt(e -> e.get(2)));
        return out;
    }

    private static long totalWeight(int[][] tree) {
        return Arrays.stream(tree).mapToLong(e -> e[2]).sum();
    }

    @TestFactory
    Stream<DynamicTest> mst() {
        return Fixtures.each(DOC.get("mst")).map(c -> DynamicTest.dynamicTest("mst: " + c.get("name").asText(), () -> {
            int n = c.get("n").asInt();
            int[][] edges = intMatrix(c.get("edges"));
            if (isError(c.get("kruskal_edges"))) {
                expectResultOrError(c.get("kruskal_edges"), () -> Kruskal.kruskal(n, edges), "kruskal");
                expectResultOrError(c.get("total_weight"), () -> Prim.prim(n, edges), "prim");
                return;
            }
            int[][] kruskal = Kruskal.kruskal(n, edges);
            assertJsonEquals(c.get("kruskal_edges"), kruskal, "kruskal edges");
            assertEquals(c.get("total_weight").asLong(), totalWeight(kruskal), "kruskal total");
            assertEquals(c.get("edge_count").asInt(), kruskal.length, "kruskal edge count");

            int[][] prim = Prim.prim(n, edges);
            assertEquals(c.get("total_weight").asLong(), totalWeight(prim), "prim total");
            assertEquals(c.get("edge_count").asInt(), prim.length, "prim edge count");
            UnionFind forest = new UnionFind(n);
            for (int[] e : prim) {
                assertTrue(forest.union(e[0], e[1]), "prim's edges must not form a cycle: " + Arrays.toString(e));
            }
            if (c.get("mst_unique").asBoolean()) {
                assertJsonEquals(c.get("normalised_edges"), normalise(prim), "prim normalised edges");
            }
        }));
    }
}
