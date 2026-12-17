package regression.algorithms;

import algorithms.dynamicprogramming.editdistance.EditDistance;
import algorithms.dynamicprogramming.longestincreasingsubsequence.LongestIncreasingSubsequence;
import algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static regression.algorithms.MoreFixtureSupport.expect;
import static regression.algorithms.MoreFixtureSupport.name;
import static regression.support.Fixtures.intArray;

/**
 * Replays the keys added to {@code algorithms/dynamicprogramming.json} by the expansion:
 * {@code lis}, {@code edit_distance} and {@code matrix_chain}. The original keys are covered by
 * {@code DynamicProgrammingFixturesTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DynamicProgrammingMoreFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/dynamicprogramming.json");

    @TestFactory
    Stream<DynamicTest> longestIncreasingSubsequence() {
        return Fixtures.each(DOC.get("lis")).map(c -> DynamicTest.dynamicTest("lis: " + name(c), () -> {
            int[] nums = intArray(c.get("array"));
            assertEquals(c.get("length").asInt(), LongestIncreasingSubsequence.lisLength(nums), "length");
            Fixtures.assertJsonEquals(c.get("sequence"), LongestIncreasingSubsequence.lisSequence(nums), "sequence");
        }));
    }

    @TestFactory
    Stream<DynamicTest> editDistance() {
        return Fixtures.each(DOC.get("edit_distance")).map(c -> DynamicTest.dynamicTest(
                "edit_distance " + c.get("a") + " " + c.get("b"), () ->
                        assertEquals(c.get("expected").asInt(), EditDistance.editDistance(c.get("a").asText(), c.get("b").asText()))));
    }

    @TestFactory
    Stream<DynamicTest> matrixChain() {
        return Fixtures.each(DOC.get("matrix_chain")).map(c -> DynamicTest.dynamicTest("matrix_chain: " + name(c), () -> {
            int[] dims = intArray(c.get("dims"));
            expect(c.get("cost"), () -> MatrixChainMultiplication.matrixChain(dims).cost(), "cost");
            expect(c.get("parenthesization"), () -> MatrixChainMultiplication.matrixChain(dims).parenthesization(), "parenthesization");
        }));
    }
}
