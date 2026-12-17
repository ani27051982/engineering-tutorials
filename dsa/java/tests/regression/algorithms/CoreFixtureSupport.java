package regression.algorithms;

import com.fasterxml.jackson.databind.JsonNode;
import regression.support.Fixtures;

import java.util.NoSuchElementException;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Helpers shared by the CORE fixture tests (sorting, searching and the graph categories). Not a
 * test class; the shared {@link Fixtures} helper is deliberately left untouched.
 *
 * @author Animesh Kumar Dubey
 */
final class CoreFixtureSupport {

    private CoreFixtureSupport() {
    }

    /**
     * Checks one fixture field: {@code "error"} means the call must fail the way the lessons
     * signal bad input ({@link IllegalArgumentException}, {@link IndexOutOfBoundsException} or
     * {@link NoSuchElementException}); any other value must equal the call's result. A
     * {@code NullPointerException} or other surprise exception is a bug and fails the test.
     *
     * @param expected the fixture value
     * @param call     produces the Java result
     * @param message  context for failures
     */
    static void expectResultOrError(JsonNode expected, Supplier<Object> call, String message) {
        if (isError(expected)) {
            RuntimeException thrown = assertThrows(RuntimeException.class, call::get, message + ": expected an error");
            assertTrue(thrown instanceof IllegalArgumentException
                            || thrown instanceof IndexOutOfBoundsException
                            || thrown instanceof NoSuchElementException,
                    () -> message + ": unexpected exception type " + thrown);
        } else {
            Fixtures.assertJsonEquals(expected, call.get(), message);
        }
    }

    /**
     * Whether a fixture value is the error marker.
     *
     * @param value a fixture value
     * @return true for the string {@code "error"}
     */
    static boolean isError(JsonNode value) {
        return value.isTextual() && "error".equals(value.asText());
    }
}
