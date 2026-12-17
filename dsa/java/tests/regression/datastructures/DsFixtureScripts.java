package regression.datastructures;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.DynamicTest;
import regression.support.Fixtures;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Helper for the data-structure fixture tests added with the expansion (not a test: the name
 * does not end in {@code Test}). It complements {@link Fixtures}, which it reuses:
 * <ul>
 *   <li>the new fixtures keep their cases under keys other than {@code "cases"}
 *       ({@code "doubly"}, {@code "deque"}, {@code "avl"}, ...);</li>
 *   <li>some cases pass constructor arguments in {@code "args"};</li>
 *   <li>besides {@link IndexOutOfBoundsException} and {@link NoSuchElementException}, an
 *       {@link IllegalArgumentException} (bad count, bad level-order list, self-loop,
 *       malformed run-length code, ...) is also an expected {@code "error"}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
final class DsFixtureScripts {

    private DsFixtureScripts() {
    }

    /** The cases under {@code key} in {@code datastructures/<file>.json}. */
    static Stream<JsonNode> cases(String file, String key) {
        JsonNode doc = Fixtures.load("datastructures/" + file + ".json");
        JsonNode cases = doc.get(key);
        if (cases == null || !cases.isArray() || cases.isEmpty()) {
            fail("fixture " + file + ".json has no cases under key " + key);
        }
        return Fixtures.each(cases);
    }

    /**
     * One dynamic test per operation-script case under {@code key}: {@code freshOps} receives the
     * case's {@code "args"} (an empty array when absent), builds one new object and returns its
     * operation map.
     */
    static Stream<DynamicTest> scripts(String file, String key,
                                       Function<JsonNode, Map<String, Function<JsonNode, Object>>> freshOps) {
        return cases(file, key).map(c -> DynamicTest.dynamicTest(
                file + "." + key + ": " + c.get("name").asText(),
                () -> run(c, freshOps.apply(args(c)))));
    }

    /** The case's constructor arguments, or an empty array. */
    static JsonNode args(JsonNode testCase) {
        JsonNode args = testCase.get("args");
        return args == null ? Fixtures.MAPPER.createArrayNode() : args;
    }

    /** Replays one script; every listed exception type counts as {@code "error"}. */
    static void run(JsonNode testCase, Map<String, Function<JsonNode, Object>> operations) {
        JsonNode ops = testCase.get("ops");
        JsonNode expected = testCase.get("expected");
        for (int i = 0; i < ops.size(); i++) {
            JsonNode op = ops.get(i);
            Function<JsonNode, Object> operation = operations.get(op.get(0).asText());
            if (operation == null) {
                fail("unknown operation " + op.get(0).asText());
            }
            Fixtures.assertJsonEquals(expected.get(i), outcome(() -> operation.apply(op)), "step " + i + " " + op);
        }
    }

    /**
     * Runs {@code call} and turns an expected failure into the JSON string {@code "error"}; any
     * other exception propagates and fails the test.
     */
    static JsonNode outcome(Supplier<Object> call) {
        try {
            Object result = call.get();
            return result == null ? NullNode.getInstance() : Fixtures.MAPPER.valueToTree(result);
        } catch (IndexOutOfBoundsException | NoSuchElementException | IllegalArgumentException e) {
            return TextNode.valueOf("error");
        }
    }

    /** A JSON array of strings as a Java list. */
    static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    /** A JSON array of integers and nulls (level-order lists) as a Java list with nulls. */
    static List<Integer> nullableInts(JsonNode array) {
        List<Integer> out = new ArrayList<>();
        array.forEach(n -> out.add(n.isNull() ? null : n.asInt()));
        return out;
    }
}
