package regression.algorithms;

import algorithms.bitmanipulation.bitmasksubsets.BitmaskSubsets;
import algorithms.bitmanipulation.countsetbits.CountSetBits;
import algorithms.bitmanipulation.poweroftwo.PowerOfTwo;
import algorithms.bitmanipulation.singlenumber.SingleNumber;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static regression.algorithms.MoreFixtureSupport.expect;
import static regression.support.Fixtures.intArray;

/**
 * Replays {@code algorithms/bitmanipulation.json}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BitManipulationFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/bitmanipulation.json");

    @TestFactory
    Stream<DynamicTest> countSetBits() {
        return Fixtures.each(DOC.get("count_set_bits")).map(c -> DynamicTest.dynamicTest("count_set_bits(" + c.get("n") + ")", () ->
                expect(c.get("expected"), () -> CountSetBits.countSetBits(c.get("n").asLong()), "count_set_bits")));
    }

    @TestFactory
    Stream<DynamicTest> isPowerOfTwo() {
        return Fixtures.each(DOC.get("is_power_of_two")).map(c -> DynamicTest.dynamicTest("is_power_of_two(" + c.get("n") + ")", () ->
                assertEquals(c.get("expected").asBoolean(), PowerOfTwo.isPowerOfTwo(c.get("n").asLong()))));
    }

    @TestFactory
    Stream<DynamicTest> singleNumber() {
        return Fixtures.each(DOC.get("single_number")).map(c -> DynamicTest.dynamicTest("single_number " + c.get("array"), () ->
                expect(c.get("expected"), () -> SingleNumber.singleNumber(intArray(c.get("array"))), "single_number")));
    }

    @TestFactory
    Stream<DynamicTest> bitmaskSubsets() {
        return Fixtures.each(DOC.get("bitmask_subsets")).map(c -> DynamicTest.dynamicTest("bitmask_subsets " + c.get("items"), () ->
                expect(c.get("expected"), () -> BitmaskSubsets.bitmaskSubsets(intArray(c.get("items"))), "bitmask_subsets")));
    }
}
