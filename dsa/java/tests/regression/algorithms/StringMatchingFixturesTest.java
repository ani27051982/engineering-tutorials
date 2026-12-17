package regression.algorithms;

import algorithms.stringmatching.kmp.KnuthMorrisPratt;
import algorithms.stringmatching.manacher.Manacher;
import algorithms.stringmatching.naive.NaiveSearch;
import algorithms.stringmatching.rabinkarp.RabinKarp;
import algorithms.stringmatching.zalgorithm.ZAlgorithm;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static regression.algorithms.MoreFixtureSupport.expect;
import static regression.algorithms.MoreFixtureSupport.name;

/**
 * Replays {@code algorithms/stringmatching.json}. Every {@code search} case runs against all four
 * search lessons (naive, KMP, Rabin-Karp, Z), which share one contract.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class StringMatchingFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/stringmatching.json");

    private static final Map<String, BiFunction<String, String, List<Integer>>> SEARCHES = Map.of(
            "naive_search", NaiveSearch::naiveSearch,
            "kmp_search", KnuthMorrisPratt::kmpSearch,
            "rabin_karp_search", RabinKarp::rabinKarpSearch,
            "z_search", ZAlgorithm::zSearch);

    @TestFactory
    Stream<DynamicTest> search() {
        return SEARCHES.entrySet().stream().sorted(Map.Entry.comparingByKey()).flatMap(e ->
                Fixtures.each(DOC.get("search")).map(c -> DynamicTest.dynamicTest(e.getKey() + ": " + name(c), () ->
                        expect(c.get("expected"), () -> e.getValue().apply(c.get("text").asText(), c.get("pattern").asText()), e.getKey()))));
    }

    @TestFactory
    Stream<DynamicTest> prefixFunction() {
        return Fixtures.each(DOC.get("prefix_function")).map(c -> DynamicTest.dynamicTest("prefix_function " + c.get("pattern"), () ->
                Fixtures.assertJsonEquals(c.get("expected"), KnuthMorrisPratt.prefixFunction(c.get("pattern").asText()), "prefix_function")));
    }

    @TestFactory
    Stream<DynamicTest> rabinKarpHash() {
        return Fixtures.each(DOC.get("rabin_karp_hash")).map(c -> DynamicTest.dynamicTest("rabin_karp_hash " + c.get("text"), () ->
                assertEquals(c.get("expected").asLong(), RabinKarp.rabinKarpHash(c.get("text").asText()))));
    }

    @TestFactory
    Stream<DynamicTest> zArray() {
        return Fixtures.each(DOC.get("z_array")).map(c -> DynamicTest.dynamicTest("z_array " + c.get("text"), () ->
                Fixtures.assertJsonEquals(c.get("expected"), ZAlgorithm.zArray(c.get("text").asText()), "z_array")));
    }

    @TestFactory
    Stream<DynamicTest> manacher() {
        return Fixtures.each(DOC.get("manacher")).map(c -> DynamicTest.dynamicTest("manacher " + c.get("text"), () ->
                assertEquals(c.get("expected").asText(), Manacher.manacher(c.get("text").asText()))));
    }
}
