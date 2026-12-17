package support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Golden-file helper for the regression suite: compares a response body with
 * {@code tests/regression/golden/<name>} and fails on any drift.
 *
 * <p>JSON is pretty-printed before comparing, so the files are easy to review in a diff and
 * whitespace differences never matter, while field order and values still do. Run
 * {@code make golden} (system property {@code golden.update=true}) to rewrite the files after an
 * intended change, then review the diff before committing.
 *
 * @author Animesh Kumar Dubey
 */
public final class Golden {

    /** Folder that holds the expected outputs, relative to the module (surefire's working dir). */
    private static final Path DIR = Paths.get("tests", "regression", "golden");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private Golden() {
    }

    /**
     * Compares a JSON body with {@code <name>.json}.
     *
     * @param name file name without extension
     * @param json the actual body
     */
    public static void assertJson(String name, String json) {
        try {
            JsonNode tree = MAPPER.readTree(json);
            String pretty = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(tree) + "\n";
            assertMatches(name + ".json", pretty);
        } catch (IOException e) {
            throw new UncheckedIOException("not JSON: " + json, e);
        }
    }

    /**
     * Compares text with the golden file {@code fileName} (or rewrites it in update mode).
     *
     * @param fileName file name including extension
     * @param actual   the actual text
     */
    public static void assertMatches(String fileName, String actual) {
        Path file = DIR.resolve(fileName);
        // Normalise Windows line endings so the files compare the same on every OS.
        String normalised = actual.replace("\r\n", "\n");
        try {
            if (Boolean.getBoolean("golden.update")) {
                Files.createDirectories(DIR);
                Files.write(file, normalised.getBytes(StandardCharsets.UTF_8));
                return;
            }
            String expected = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertEquals(expected, normalised, "response drifted from " + file + " (run `make golden` if intended)");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
