package regression.algorithms;

import algorithms.searching.binarysearch.BinarySearch;
import algorithms.searching.binarysearchonanswer.BinarySearchOnAnswer;
import algorithms.searching.exponentialsearch.ExponentialSearch;
import algorithms.searching.interpolationsearch.InterpolationSearch;
import algorithms.searching.jumpsearch.JumpSearch;
import algorithms.searching.linearsearch.LinearSearch;
import algorithms.searching.ternarysearch.TernarySearch;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.ToIntBiFunction;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static regression.algorithms.CoreFixtureSupport.expectResultOrError;
import static regression.support.Fixtures.intArray;
import static regression.support.Fixtures.ints;

/**
 * Replays the keys of {@code algorithms/searching.json} added by the expansion
 * ({@code sorted_search}, {@code linear_search}, {@code search_rotated}, {@code ternary_search},
 * {@code integer_sqrt}, {@code ship_within_days}, {@code min_eating_speed}), plus the original
 * {@code cases} for the three new sorted searches ({@code SearchingFixturesTest} covers binary
 * search and lower bound there).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreSearchingFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/searching.json");

    /** The sorted searches by fixture name; each returns the leftmost index or -1. */
    private static Map<String, ToIntBiFunction<List<Integer>, Integer>> sortedSearches() {
        Map<String, ToIntBiFunction<List<Integer>, Integer>> searches = new LinkedHashMap<>();
        searches.put("binary_search", BinarySearch::binarySearch);
        searches.put("jump_search", JumpSearch::jumpSearch);
        searches.put("interpolation_search", InterpolationSearch::interpolationSearch);
        searches.put("exponential_search", ExponentialSearch::exponentialSearch);
        return searches;
    }

    private static Stream<DynamicTest> cases(String key, Consumer<JsonNode> check) {
        return Fixtures.each(DOC.get(key)).map(c -> DynamicTest.dynamicTest(
                key + ": " + (c.has("name") ? c.get("name").asText() : c.toString()), () -> check.accept(c)));
    }

    @TestFactory
    Stream<DynamicTest> originalCasesForTheNewSortedSearches() {
        Map<String, ToIntBiFunction<List<Integer>, Integer>> searches = sortedSearches();
        return cases("cases", c -> {
            List<Integer> array = ints(c.get("array"));
            int target = c.get("target").asInt();
            for (String name : List.of("jump_search", "interpolation_search", "exponential_search")) {
                assertEquals(c.get("binary_search").asInt(), searches.get(name).applyAsInt(array, target), name);
            }
        });
    }

    @TestFactory
    Stream<DynamicTest> sortedSearch() {
        Map<String, ToIntBiFunction<List<Integer>, Integer>> searches = sortedSearches();
        List<String> listed = Fixtures.each(DOC.get("sorted_search_algorithms")).map(JsonNode::asText).toList();
        return cases("sorted_search", c -> {
            List<Integer> array = ints(c.get("array"));
            int target = c.get("target").asInt();
            for (String name : listed) {
                ToIntBiFunction<List<Integer>, Integer> search = searches.get(name);
                assertNotNull(search, "the fixture lists " + name + " but no Java implementation is mapped");
                assertEquals(c.get("expected").asInt(), search.applyAsInt(array, target), name);
            }
            assertEquals(c.get("lower_bound").asInt(), BinarySearch.lowerBound(array, target), "lower_bound");
        });
    }

    @TestFactory
    Stream<DynamicTest> linearSearch() {
        return cases("linear_search", c -> assertEquals(c.get("expected").asInt(),
                LinearSearch.linearSearch(ints(c.get("array")), c.get("target").asInt())));
    }

    @TestFactory
    Stream<DynamicTest> searchRotated() {
        return cases("search_rotated", c -> assertEquals(c.get("expected").asInt(),
                BinarySearch.searchRotated(ints(c.get("array")), c.get("target").asInt())));
    }

    @TestFactory
    Stream<DynamicTest> ternarySearch() {
        return cases("ternary_search", c -> expectResultOrError(c.get("expected"),
                () -> TernarySearch.ternarySearch(ints(c.get("array"))), "ternary_search"));
    }

    @TestFactory
    Stream<DynamicTest> integerSqrt() {
        return cases("integer_sqrt", c -> expectResultOrError(c.get("expected"),
                () -> BinarySearchOnAnswer.integerSquareRoot(c.get("n").asLong()), "integer_sqrt(" + c.get("n") + ")"));
    }

    @TestFactory
    Stream<DynamicTest> shipWithinDays() {
        return cases("ship_within_days", c -> expectResultOrError(c.get("expected"),
                () -> BinarySearchOnAnswer.shipWithinDays(intArray(c.get("weights")), c.get("days").asInt()), "ship_within_days"));
    }

    @TestFactory
    Stream<DynamicTest> minEatingSpeed() {
        return cases("min_eating_speed", c -> expectResultOrError(c.get("expected"),
                () -> BinarySearchOnAnswer.minEatingSpeed(intArray(c.get("piles")), c.get("h").asLong()), "min_eating_speed"));
    }
}
