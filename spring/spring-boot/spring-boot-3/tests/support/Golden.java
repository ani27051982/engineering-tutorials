package support;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Golden-file helper for the regression suite: compares an HTTP response body with
 * {@code tests/regression/golden/<name>.json}.
 *
 * <p>The body is parsed and pretty-printed before comparing, so whitespace differences don't matter
 * but every key, value and the key order do (key order is part of what clients see).
 * Run {@code make golden} (system property {@code golden.update=true}) to rewrite the files after an
 * intended change, then review the diff in git.
 *
 * @author Animesh Kumar Dubey
 */
public final class Golden {

    /** Folder of the expected bodies, relative to the module (surefire's working directory). */
    private static final Path DIR = Paths.get("tests", "regression", "golden");

    /** Pretty printer used for both sides of the comparison. */
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private Golden() {
    }

    /**
     * Asserts that {@code json} equals the golden file {@code name}.json (or rewrites it in update mode).
     *
     * @param name file name without extension
     * @param json the actual response body
     */
    public static void assertJson(String name, String json) {
        Path file = DIR.resolve(name + ".json");
        String actual = pretty(json);
        try {
            if (Boolean.getBoolean("golden.update")) {
                Files.createDirectories(DIR);
                Files.write(file, actual.getBytes(StandardCharsets.UTF_8));
                return;
            }
            String expected = pretty(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            assertEquals(expected, actual, "response drifted from " + file + " (run `make golden` if intended)");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Parses and re-prints JSON with a fixed indentation and a trailing newline. */
    private static String pretty(String json) {
        try {
            JsonNode tree = MAPPER.readTree(json);
            return MAPPER.writeValueAsString(tree).replace("\r\n", "\n") + "\n";
        } catch (IOException e) {
            throw new UncheckedIOException("not valid JSON: " + json, e);
        }
    }
}
