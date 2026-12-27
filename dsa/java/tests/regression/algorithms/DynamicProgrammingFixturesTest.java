package regression.algorithms;

import algorithms.dynamicprogramming.coinchange.CoinChange;
import algorithms.dynamicprogramming.fibonacci.Fibonacci;
import algorithms.dynamicprogramming.knapsack.Knapsack;
import algorithms.dynamicprogramming.longestcommonsubsequence.LongestCommonSubsequence;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static regression.support.Fixtures.intArray;

/**
 * Replays {@code algorithms/dynamicprogramming.json}: Fibonacci, coin change,
 * LCS and knapsack.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DynamicProgrammingFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/dynamicprogramming.json");

    @TestFactory
    Stream<DynamicTest> fibonacci() {
        return Fixtures.each(DOC.get("fibonacci")).map(c -> DynamicTest.dynamicTest("fibonacci(" + c.get("n") + ")", () -> {
            int n = c.get("n").asInt();
            long expected = c.get("expected").asLong();
            assertEquals(expected, Fibonacci.fibonacciMemo(n), "memo");
            assertEquals(expected, Fibonacci.fibonacciBottomUp(n), "bottom-up");
        }));
    }

    @TestFactory
    Stream<DynamicTest> coinChange() {
        return Fixtures.each(DOC.get("coin_change")).map(c -> DynamicTest.dynamicTest("coin_change " + c.get("coins") + " " + c.get("amount"), () ->
                assertEquals(c.get("expected").asInt(), CoinChange.coinChange(intArray(c.get("coins")), c.get("amount").asInt()))));
    }

    @TestFactory
    Stream<DynamicTest> longestCommonSubsequence() {
        return Fixtures.each(DOC.get("lcs")).map(c -> DynamicTest.dynamicTest("lcs " + c.get("a") + " " + c.get("b"), () ->
                assertEquals(c.get("expected").asInt(), LongestCommonSubsequence.lcs(c.get("a").asText(), c.get("b").asText()))));
    }

    @TestFactory
    Stream<DynamicTest> knapsack() {
        return Fixtures.each(DOC.get("knapsack")).map(c -> DynamicTest.dynamicTest("knapsack " + c.get("weights") + " cap " + c.get("capacity"), () ->
                assertEquals(c.get("expected").asLong(), Knapsack.knapsack(
                        intArray(c.get("weights")), intArray(c.get("values")), c.get("capacity").asInt()))));
    }
}
