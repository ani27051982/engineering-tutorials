package support;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * Golden-file helper for the regression suite: compares text or JSON with a file in
 * {@code tests/regression/golden/}.
 *
 * <p>JSON is normalised before comparing (parsed, keys sorted, pretty-printed), so a golden file
 * only changes when the content changes, not when a map iterates differently. Run
 * {@code make golden} (system property {@code golden.update=true}) to rewrite the files after an
 * intended change, then review the diff like any other code change.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class Golden {

    /** Folder of the expected outputs, relative to the module (Surefire's working directory). */
    private static final Path DIR = Paths.get("tests", "regression", "golden");

    /** Jackson 2 (what LangChain4j 1.x uses): sorted keys and indentation for a canonical layout. */
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(SerializationFeature.INDENT_OUTPUT);

    private Golden() {
    }

    /** Asserts that {@code actual} equals the golden file, or rewrites it in update mode. */
    public static void assertMatches(String fileName, String actual) {
        Path file = DIR.resolve(fileName);
        String normalised = actual.replace("\r\n", "\n");
        if (!normalised.endsWith("\n")) {
            normalised = normalised + "\n";
        }
        try {
            if (Boolean.getBoolean("golden.update")) {
                Files.createDirectories(DIR);
                Files.writeString(file, normalised, StandardCharsets.UTF_8);
                return;
            }
            String expected = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertEquals(expected, normalised, "output drifted from " + file + " (run `make golden` if intended)");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Asserts that a JSON document matches the golden file after canonical formatting. */
    public static void assertJsonMatches(String fileName, String json) {
        assertMatches(fileName, canonical(json));
    }

    /** Serialises any value (maps, lists, records) canonically and compares it. */
    public static void assertValueMatches(String fileName, Object value) {
        try {
            assertJsonMatches(fileName, JSON.writeValueAsString(value));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("cannot serialise " + value, e);
        }
    }

    /** Re-formats JSON canonically: keys sorted at every level, two-space indentation. */
    public static String canonical(String json) {
        try {
            JsonNode tree = JSON.readTree(json);
            // Converting through Object makes ORDER_MAP_ENTRIES_BY_KEYS apply to nested objects too.
            Object plain = JSON.treeToValue(tree, Object.class);
            return JSON.writeValueAsString(plain);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("not JSON: " + json, e);
        }
    }
}
