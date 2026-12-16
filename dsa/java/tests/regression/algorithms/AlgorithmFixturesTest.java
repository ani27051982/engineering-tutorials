package regression.algorithms;

import algorithms.dynamicprogramming.DynamicProgramming;
import algorithms.graph.Graph;
import algorithms.searching.Searching;
import algorithms.sorting.Sorting;
import algorithms.twopointers.TwoPointers;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;
import regression.support.Fixtures;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static regression.support.Fixtures.assertJsonEquals;
import static regression.support.Fixtures.intArray;
import static regression.support.Fixtures.ints;

/** Replays the shared algorithm fixtures (sorting, searching, graph, DP, two pointers). */
@Tag("regression")
class AlgorithmFixturesTest {

    private static Stream<JsonNode> each(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    private static DynamicTest test(String name, Executable body) {
        return DynamicTest.dynamicTest(name, body);
    }

    @TestFactory
    Stream<DynamicNode> sorting() {
        Map<String, UnaryOperator<List<Integer>>> sorts = Map.of(
                "insertionSort", Sorting::insertionSort,
                "mergeSort", Sorting::mergeSort,
                "quickSort", Sorting::quickSort,
                "heapSort", Sorting::heapSort);
        JsonNode cases = Fixtures.load("sorting").get("cases");
        return sorts.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(sort -> DynamicContainer.dynamicContainer(sort.getKey(), each(cases).map(c ->
                        test("sorting: " + c.get("name").asText(), () ->
                                assertJsonEquals(c.get("expected"), sort.getValue().apply(ints(c.get("input"))),
                                        sort.getKey())))));
    }

    @TestFactory
    Stream<DynamicTest> searching() {
        return each(Fixtures.load("searching").get("cases")).map(c -> test("searching: " + c.get("name").asText(), () -> {
            List<Integer> array = ints(c.get("array"));
            int target = c.get("target").asInt();
            assertEquals(c.get("binary_search").asInt(), Searching.binarySearch(array, target), "binary_search");
            assertEquals(c.get("lower_bound").asInt(), Searching.lowerBound(array, target), "lower_bound");
        }));
    }

    /** Builds a graph from a fixture case's n, directed and edges ([u, v] or [u, v, w]). */
    private static Graph graphOf(JsonNode c, boolean directed) {
        Graph g = new Graph(c.get("n").asInt(), directed);
        for (JsonNode e : c.get("edges")) {
            g.addEdge(e.get(0).asInt(), e.get(1).asInt(), e.size() > 2 ? e.get(2).asInt() : 1);
        }
        return g;
    }

    @TestFactory
    Stream<DynamicTest> graph() {
        JsonNode doc = Fixtures.load("graph");
        Stream<DynamicTest> traversal = each(doc.get("traversal")).map(c -> test("traversal: " + c.get("name").asText(), () -> {
            Graph g = graphOf(c, c.get("directed").asBoolean());
            int source = c.get("source").asInt();
            assertJsonEquals(c.get("bfs"), g.bfs(source), "bfs");
            assertJsonEquals(c.get("dfs"), g.dfs(source), "dfs");
        }));
        Stream<DynamicTest> shortest = each(doc.get("shortest_path")).map(c -> test("dijkstra: " + c.get("name").asText(), () ->
                assertJsonEquals(c.get("distances"),
                        graphOf(c, c.get("directed").asBoolean()).dijkstra(c.get("source").asInt()), "distances")));
        Stream<DynamicTest> topological = each(doc.get("topological")).map(c -> test("topological: " + c.get("name").asText(), () ->
                assertJsonEquals(c.get("order"), graphOf(c, true).topologicalSort(), "order")));
        return Stream.of(traversal, shortest, topological).flatMap(Function.identity());
    }

    @TestFactory
    Stream<DynamicTest> dynamicProgramming() {
        JsonNode doc = Fixtures.load("dynamicprogramming");
        Stream<DynamicTest> fibonacci = each(doc.get("fibonacci")).map(c -> test("fibonacci(" + c.get("n") + ")", () -> {
            int n = c.get("n").asInt();
            long expected = c.get("expected").asLong();
            assertEquals(expected, DynamicProgramming.fibonacciMemo(n), "memo");
            assertEquals(expected, DynamicProgramming.fibonacciBottomUp(n), "bottom-up");
        }));
        Stream<DynamicTest> coins = each(doc.get("coin_change")).map(c -> test("coin_change " + c.get("coins") + " " + c.get("amount"), () ->
                assertEquals(c.get("expected").asInt(),
                        DynamicProgramming.coinChange(intArray(c.get("coins")), c.get("amount").asInt()))));
        Stream<DynamicTest> lcs = each(doc.get("lcs")).map(c -> test("lcs " + c.get("a") + " " + c.get("b"), () ->
                assertEquals(c.get("expected").asInt(), DynamicProgramming.lcs(c.get("a").asText(), c.get("b").asText()))));
        Stream<DynamicTest> knapsack = each(doc.get("knapsack")).map(c -> test("knapsack " + c.get("weights") + " cap " + c.get("capacity"), () ->
                assertEquals(c.get("expected").asInt(), DynamicProgramming.knapsack(
                        intArray(c.get("weights")), intArray(c.get("values")), c.get("capacity").asInt()))));
        return Stream.of(fibonacci, coins, lcs, knapsack).flatMap(Function.identity());
    }

    @TestFactory
    Stream<DynamicTest> twoPointers() {
        JsonNode doc = Fixtures.load("twopointers");
        Stream<DynamicTest> pairSum = each(doc.get("pair_sum")).map(c -> test("pair_sum " + c.get("array") + " -> " + c.get("target"), () ->
                assertJsonEquals(c.get("expected"), TwoPointers.pairSum(ints(c.get("array")), c.get("target").asInt()), "pair_sum")));
        Stream<DynamicTest> dedupe = each(doc.get("remove_duplicates")).map(c -> test("remove_duplicates " + c.get("array"), () ->
                assertJsonEquals(c.get("expected"), TwoPointers.removeDuplicates(ints(c.get("array"))), "remove_duplicates")));
        Stream<DynamicTest> palindrome = each(doc.get("is_palindrome")).map(c -> test("is_palindrome " + c.get("text"), () ->
                assertEquals(c.get("expected").asBoolean(), TwoPointers.isPalindrome(c.get("text").asText()))));
        Stream<DynamicTest> area = each(doc.get("max_area")).map(c -> test("max_area " + c.get("heights"), () ->
                assertEquals(c.get("expected").asLong(), TwoPointers.maxArea(ints(c.get("heights"))))));
        return Stream.of(pairSum, dedupe, palindrome, area).flatMap(Function.identity());
    }
}
