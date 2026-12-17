package regression.algorithms;

import algorithms.searching.binarysearch.BinarySearch;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static regression.support.Fixtures.ints;

/**
 * Replays {@code algorithms/searching.json}: leftmost binary search and lower
 * bound.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class SearchingFixturesTest {

    @TestFactory
    Stream<DynamicTest> binarySearchAndLowerBound() {
        return Fixtures.each(Fixtures.load("algorithms/searching.json").get("cases")).map(c ->
                DynamicTest.dynamicTest("searching: " + c.get("name").asText(), () -> {
                    List<Integer> array = ints(c.get("array"));
                    int target = c.get("target").asInt();
                    assertEquals(c.get("binary_search").asInt(), BinarySearch.binarySearch(array, target), "binary_search");
                    assertEquals(c.get("lower_bound").asInt(), BinarySearch.lowerBound(array, target), "lower_bound");
                }));
    }
}
