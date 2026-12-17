package regression.algorithms;

import com.fasterxml.jackson.databind.JsonNode;
import regression.support.Fixtures;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Small helpers shared by the fixture tests of the "more algorithms" categories (dynamic
 * programming, greedy, backtracking, divide and conquer, two pointers, sliding window, string
 * matching, bit manipulation, math). Not a test: the name does not end in {@code Test}.
 *
 * @author Animesh Kumar Dubey
 */
final class MoreFixtureSupport {

    private MoreFixtureSupport() {
    }

    /** True when the fixture value is the {@code "error"} marker. */
    static boolean isError(JsonNode expected) {
        return expected.isTextual() && "error".equals(expected.asText());
    }

    /**
     * Checks one call against a fixture value: {@code "error"} means the call must throw
     * {@link IllegalArgumentException}; anything else is compared with
     * {@link Fixtures#assertJsonEquals}.
     */
    static void expect(JsonNode expected, Supplier<Object> call, String message) {
        if (isError(expected)) {
            assertThrows(IllegalArgumentException.class, call::get, message + ": expected an error");
        } else {
            Fixtures.assertJsonEquals(expected, call.get(), message);
        }
    }

    /** A JSON array of strings as a list. */
    static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    /** The case's {@code name} field, or the whole case as text when it has none. */
    static String name(JsonNode testCase) {
        return testCase.has("name") ? testCase.get("name").asText() : testCase.toString();
    }
}
