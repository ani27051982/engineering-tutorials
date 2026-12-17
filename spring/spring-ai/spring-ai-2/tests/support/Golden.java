package support;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

// Jackson 3 (Boot 4 / Spring AI 2.x): packages tools.jackson.*, unchecked JacksonException,
// immutable mappers configured through a builder.
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Golden-file helper for the regression suite: compares text or JSON with a file in
 * {@code tests/regression/golden/}.
 *
 * <p>JSON is normalised before comparing (parsed, keys sorted, pretty-printed), so the golden file
 * only changes when the content changes, not when a map happens to iterate differently. Run
 * {@code make golden} (system property {@code golden.update=true}) to rewrite the files after an
 * intended change, then review the diff like any other code change.
 *
 * @author Animesh Kumar Dubey
 */
public final class Golden {

    /** Folder that holds the expected outputs, relative to the module (surefire's working directory). */
    private static final Path DIR = Paths.get("tests", "regression", "golden");

    /** Sorted keys + indentation: a canonical, diff-friendly JSON layout. */
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    private Golden() {
    }

    /**
     * Asserts that {@code actual} equals the golden file (or rewrites it in update mode).
     *
     * @param fileName file name inside the golden folder, e.g. {@code schema.txt}
     * @param actual   the text produced by the code under test
     */
    public static void assertMatches(String fileName, String actual) {
        Path file = DIR.resolve(fileName);
        // Normalise line endings so the files compare the same on every OS.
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

    /**
     * Asserts that a JSON document matches the golden file after canonical formatting.
     *
     * @param fileName file name inside the golden folder, e.g. {@code recommend.json}
     * @param json     raw JSON text (for example an HTTP response body)
     */
    public static void assertJsonMatches(String fileName, String json) {
        assertMatches(fileName, canonical(json));
    }

    /**
     * Re-formats JSON canonically: keys sorted at every level, two-space indentation.
     *
     * @param json raw JSON
     * @return the canonical form
     */
    public static String canonical(String json) {
        try {
            JsonNode tree = JSON.readTree(json);
            // Converting through Object makes ORDER_MAP_ENTRIES_BY_KEYS apply to nested objects too.
            Object plain = JSON.treeToValue(tree, Object.class);
            return JSON.writeValueAsString(plain);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("not JSON: " + json, e);
        }
    }
}
