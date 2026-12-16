package regression.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Helpers for the shared JSON fixtures in {@code dsa/fixtures/regression}.
 *
 * <p>The fixtures are produced by {@code tools/generate_fixtures.py} and read by all six
 * languages, so a disagreement with them means this implementation drifted from the
 * reference. Encoding: {@code null} = the operation returns nothing, {@code "error"} = the
 * operation must fail.
 */
public final class Fixtures {

    /** Shared, thread-safe Jackson mapper. */
    public static final ObjectMapper MAPPER = new ObjectMapper();

    /** Fixture directory, relative to the dsa/java folder (Surefire's working directory). */
    private static final Path DIRECTORY = Path.of("..", "fixtures", "regression");

    /**
     * Numbers compare by value, so the JSON {@code 55} (an IntNode) equals a Java {@code long}
     * 55 (a LongNode). Every other leaf compares with {@code equals}.
     */
    private static final Comparator<JsonNode> NUMERIC_AWARE = (a, b) -> {
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue());
        }
        return a.equals(b) ? 0 : 1;
    };

    private Fixtures() {
    }

    /**
     * Reads {@code ../fixtures/regression/<name>.json}.
     *
     * @param name file name without extension, e.g. {@code "array"}
     * @return the parsed document
     */
    public static JsonNode load(String name) {
        try {
            return MAPPER.readTree(DIRECTORY.resolve(name + ".json").toFile());
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read fixture " + name, e);
        }
    }

    /**
     * Converts a JSON array of integers into a Java list.
     *
     * @param array a JSON array of integers
     * @return the values as a list
     */
    public static List<Integer> ints(JsonNode array) {
        List<Integer> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asInt()));
        return out;
    }

    /**
     * Converts a JSON array of integers into an {@code int[]}.
     *
     * @param array a JSON array of integers
     * @return the values as an array
     */
    public static int[] intArray(JsonNode array) {
        return ints(array).stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * Asserts that a Java value equals a JSON value, comparing numbers by value.
     *
     * @param expected the JSON value from the fixture
     * @param actual   the Java result ({@code null}, a boxed primitive, a String, a List or an array)
     * @param message  context for the failure message
     */
    public static void assertJsonEquals(JsonNode expected, Object actual, String message) {
        JsonNode actualNode = actual == null ? NullNode.getInstance() : MAPPER.valueToTree(actual);
        assertTrue(expected.equals(NUMERIC_AWARE, actualNode),
                () -> message + ": expected " + expected + " but got " + actualNode);
    }

    /**
     * Runs one operation-script case: applies {@code ops[i]} to a fresh object and checks the
     * result against {@code expected[i]}.
     *
     * <p>An operation that throws {@link IndexOutOfBoundsException} or
     * {@link NoSuchElementException} produces {@code "error"}; any other exception is a bug and
     * fails the test.
     *
     * @param testCase   a fixture case with {@code ops} and {@code expected}
     * @param operations op name (snake_case, as in the JSON) to a function of the op's argument
     *                   array (index 0 is the name) returning the result, or {@code null} for
     *                   mutators; the map must be bound to one fresh object
     */
    public static void runScript(JsonNode testCase, Map<String, Function<JsonNode, Object>> operations) {
        JsonNode ops = testCase.get("ops");
        JsonNode expected = testCase.get("expected");
        for (int i = 0; i < ops.size(); i++) {
            JsonNode op = ops.get(i);
            String name = op.get(0).asText();
            Function<JsonNode, Object> operation = operations.get(name);
            if (operation == null) {
                fail("unknown operation " + name);
            }
            JsonNode actual;
            try {
                Object result = operation.apply(op);
                actual = result == null ? NullNode.getInstance() : MAPPER.valueToTree(result);
            } catch (IndexOutOfBoundsException | NoSuchElementException e) {
                actual = TextNode.valueOf("error");
            }
            assertJsonEquals(expected.get(i), actual, "step " + i + " " + op);
        }
    }
}
