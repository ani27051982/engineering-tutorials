package regression.algorithms;

import algorithms.slidingwindow.longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats;
import algorithms.slidingwindow.maxsumsubarray.MaxSumSubarray;
import algorithms.slidingwindow.minimumwindowsubstring.MinimumWindowSubstring;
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
 * Replays {@code algorithms/slidingwindow.json}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class SlidingWindowFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/slidingwindow.json");

    @TestFactory
    Stream<DynamicTest> maxSumSubarray() {
        return Fixtures.each(DOC.get("max_sum_subarray")).map(c -> DynamicTest.dynamicTest("max_sum_subarray: " + name(c), () ->
                expect(c.get("expected"), () -> MaxSumSubarray.maxSumSubarray(intArray(c.get("array")), c.get("k").asInt()), "max_sum_subarray")));
    }

    @TestFactory
    Stream<DynamicTest> longestSubstringWithoutRepeats() {
        return Fixtures.each(DOC.get("longest_substring_without_repeats")).map(c -> DynamicTest.dynamicTest(
                "longest_substring_without_repeats " + c.get("text"), () -> {
                    String result = LongestSubstringWithoutRepeats.longestSubstringWithoutRepeats(c.get("text").asText());
                    assertEquals(c.get("substring").asText(), result, "substring");
                    assertEquals(c.get("length").asInt(), result.length(), "length");
                }));
    }

    @TestFactory
    Stream<DynamicTest> minimumWindowSubstring() {
        return Fixtures.each(DOC.get("minimum_window_substring")).map(c -> DynamicTest.dynamicTest(
                "minimum_window_substring " + c.get("s") + " " + c.get("t"), () ->
                        assertEquals(c.get("expected").asText(),
                                MinimumWindowSubstring.minimumWindowSubstring(c.get("s").asText(), c.get("t").asText()))));
    }
}
