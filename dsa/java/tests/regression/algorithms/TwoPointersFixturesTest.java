package regression.algorithms;

import algorithms.twopointers.containerwithmostwater.ContainerWithMostWater;
import algorithms.twopointers.pairsum.PairSum;
import algorithms.twopointers.removeduplicates.RemoveDuplicates;
import algorithms.twopointers.validpalindrome.ValidPalindrome;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static regression.support.Fixtures.assertJsonEquals;
import static regression.support.Fixtures.ints;

/**
 * Replays {@code algorithms/twopointers.json}: pair sum, remove duplicates, valid palindrome and
 * container with most water.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class TwoPointersFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/twopointers.json");

    @TestFactory
    Stream<DynamicTest> pairSum() {
        return Fixtures.each(DOC.get("pair_sum")).map(c -> DynamicTest.dynamicTest("pair_sum " + c.get("array") + " -> " + c.get("target"), () ->
                assertJsonEquals(c.get("expected"), PairSum.pairSum(ints(c.get("array")), c.get("target").asInt()), "pair_sum")));
    }

    @TestFactory
    Stream<DynamicTest> removeDuplicates() {
        return Fixtures.each(DOC.get("remove_duplicates")).map(c -> DynamicTest.dynamicTest("remove_duplicates " + c.get("array"), () ->
                assertJsonEquals(c.get("expected"), RemoveDuplicates.removeDuplicates(ints(c.get("array"))), "remove_duplicates")));
    }

    @TestFactory
    Stream<DynamicTest> isPalindrome() {
        return Fixtures.each(DOC.get("is_palindrome")).map(c -> DynamicTest.dynamicTest("is_palindrome " + c.get("text"), () ->
                assertEquals(c.get("expected").asBoolean(), ValidPalindrome.isPalindrome(c.get("text").asText()))));
    }

    @TestFactory
    Stream<DynamicTest> maxArea() {
        return Fixtures.each(DOC.get("max_area")).map(c -> DynamicTest.dynamicTest("max_area " + c.get("heights"), () ->
                assertEquals(c.get("expected").asLong(), ContainerWithMostWater.maxArea(ints(c.get("heights"))))));
    }
}
