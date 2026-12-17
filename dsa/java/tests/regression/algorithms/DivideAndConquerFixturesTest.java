package regression.algorithms;

import algorithms.divideandconquer.closestpair.ClosestPair;
import algorithms.divideandconquer.mergesort.MergeSortInversions;
import algorithms.divideandconquer.quickselect.QuickSelect;
import algorithms.divideandconquer.strassen.Strassen;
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
import static regression.support.Fixtures.intMatrix;

/**
 * Replays {@code algorithms/divideandconquer.json}: inversions, quickselect,
 * closest pair, Strassen.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DivideAndConquerFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/divideandconquer.json");

    @TestFactory
    Stream<DynamicTest> inversions() {
        return Fixtures.each(DOC.get("inversions")).map(c -> DynamicTest.dynamicTest("inversions: " + name(c), () -> {
            MergeSortInversions.Result r = MergeSortInversions.mergeSortCountInversions(intArray(c.get("array")));
            Fixtures.assertJsonEquals(c.get("sorted"), r.sorted(), "sorted");
            assertEquals(c.get("inversions").asLong(), r.inversions(), "inversions");
        }));
    }

    @TestFactory
    Stream<DynamicTest> quickselect() {
        return Fixtures.each(DOC.get("quickselect")).map(c -> DynamicTest.dynamicTest("quickselect: " + name(c), () ->
                expect(c.get("expected"), () -> QuickSelect.quickselect(intArray(c.get("array")), c.get("k").asInt()), "quickselect")));
    }

    @TestFactory
    Stream<DynamicTest> closestPair() {
        return Fixtures.each(DOC.get("closest_pair")).map(c -> DynamicTest.dynamicTest("closest_pair: " + name(c), () ->
                expect(c.get("expected"), () -> ClosestPair.closestPair(intMatrix(c.get("points"))), "closest_pair")));
    }

    @TestFactory
    Stream<DynamicTest> strassen() {
        return Fixtures.each(DOC.get("strassen")).map(c -> DynamicTest.dynamicTest("strassen: " + name(c), () ->
                expect(c.get("expected"), () -> Strassen.strassen(intMatrix(c.get("a")), intMatrix(c.get("b"))), "strassen")));
    }
}
