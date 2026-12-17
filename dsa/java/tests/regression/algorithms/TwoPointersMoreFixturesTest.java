package regression.algorithms;

import algorithms.twopointers.threesum.ThreeSum;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.stream.Stream;

import static regression.algorithms.MoreFixtureSupport.name;
import static regression.support.Fixtures.intArray;

/**
 * Replays the key added to {@code algorithms/twopointers.json} by the expansion:
 * {@code three_sum}. The original keys are covered by {@code TwoPointersFixturesTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class TwoPointersMoreFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/twopointers.json");

    @TestFactory
    Stream<DynamicTest> threeSum() {
        return Fixtures.each(DOC.get("three_sum")).map(c -> DynamicTest.dynamicTest("three_sum: " + name(c), () ->
                Fixtures.assertJsonEquals(c.get("expected"),
                        ThreeSum.threeSum(intArray(c.get("array")), c.get("target").asLong()), "three_sum")));
    }
}
