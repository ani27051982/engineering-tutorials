package regression.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.DynamicTest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The one shared helper of the regression suite: loads the JSON fixtures in
 * {@code dsa/fixtures/regression} and replays them.
 *
 * <p>Lesson authors READ this class and call it from their own fixture test file; adding a lesson
 * should never require editing it. Typical calls:
 * <pre>{@code
 * JsonNode doc = Fixtures.load("algorithms/searching.json");
 * Fixtures.each(doc.get("cases")).map(c -> ...);                       // one DynamicTest per case
 * Fixtures.scriptTests("datastructures/stack.json", () -> Map.of(...)); // operation scripts
 * Fixtures.sortingTests("bubbleSort", BubbleSort::bubbleSort);         // sorting.json cases
 * }</pre>
 *
 * <p>The fixtures are produced by {@code tools/generate_fixtures.py} and read by all six
 * languages, so a disagreement with them means this implementation drifted from the reference.
 * Encoding: {@code null} = the operation returns nothing, {@code "error"} = the operation must
 * fail.
 *
 * @author Animesh Kumar Dubey
 */
public final class Fixtures {

    /** Shared, thread-safe Jackson mapper. */
    public static final ObjectMapper MAPPER = new ObjectMapper();

    /** {@code dsa/fixtures/regression}, relative to the dsa/java folder (Surefire's working directory). */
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
     * Reads a fixture file.
     *
     * @param relativePath path below {@code dsa/fixtures/regression}, with extension, e.g.
     *                     {@code "algorithms/sorting.json"} or {@code "datastructures/stack.json"}
     * @return the parsed document
     */
    public static JsonNode load(String relativePath) {
        try {
            return MAPPER.readTree(DIRECTORY.resolve(relativePath).toFile());
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read fixture " + relativePath, e);
        }
    }

    /**
     * Streams the elements of a JSON array, e.g. {@code each(doc.get("cases"))}.
     *
     * @param array a JSON array
     * @return its elements in order
     */
    public static Stream<JsonNode> each(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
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
     * Converts a JSON array of integer arrays (rows may differ in length) into an {@code int[][]}.
     * Graph fixtures use it for {@code edges}: each row is {@code [u, v]} or {@code [u, v, w]}.
     *
     * @param rows a JSON array of JSON arrays of integers
     * @return the rows as a jagged array
     */
    public static int[][] intMatrix(JsonNode rows) {
        return each(rows).map(Fixtures::intArray).toArray(int[][]::new);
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

    /**
     * One dynamic test per case of an operation-script fixture ({@code {"cases": [{name, ops,
     * expected}]}}), each replayed with {@link #runScript} against a fresh object.
     *
     * @param relativePath fixture path, e.g. {@code "datastructures/stack.json"}
     * @param freshOps     called once per case; must create a new object and return its
     *                     operation map (see {@link #runScript})
     * @return the tests, named {@code "<file>: <case name>"}
     */
    public static Stream<DynamicTest> scriptTests(String relativePath,
                                                  Supplier<Map<String, Function<JsonNode, Object>>> freshOps) {
        return each(load(relativePath).get("cases"))
                .map(c -> DynamicTest.dynamicTest(relativePath + ": " + c.get("name").asText(),
                        () -> runScript(c, freshOps.get())));
    }

    /**
     * One dynamic test per case of {@code algorithms/sorting.json}, run against one sort. Each
     * sorting lesson's fixture test calls this with its own sort, so a new sort never edits
     * another lesson's test.
     *
     * @param sortName name for the report, e.g. {@code "mergeSort"}
     * @param sort     returns a new ascending list
     * @return the tests, named {@code "<sortName>: <case name>"}
     */
    public static Stream<DynamicTest> sortingTests(String sortName, UnaryOperator<List<Integer>> sort) {
        return each(load("algorithms/sorting.json").get("cases"))
                .map(c -> DynamicTest.dynamicTest(sortName + ": " + c.get("name").asText(),
                        () -> assertJsonEquals(c.get("expected"), sort.apply(ints(c.get("input"))), sortName)));
    }
}
