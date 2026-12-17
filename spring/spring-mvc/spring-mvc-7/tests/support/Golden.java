package support;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Golden-file helper for the regression suite: compares a response body with
 * {@code tests/regression/golden/<name>} and fails on any drift.
 *
 * <p>JSON is parsed and pretty-printed with Jackson 3 before comparing, so whitespace never
 * matters while field order and values still do. Run {@code make golden} (system property
 * {@code golden.update=true}) to rewrite the files after an intended change, then review the diff.
 *
 * @author Animesh Kumar Dubey
 */
public final class Golden {

    /** Folder of the expected outputs, relative to the module (surefire's working directory). */
    private static final Path DIR = Path.of("tests", "regression", "golden");

    /** A plain Jackson 3 mapper: only used to normalise formatting, not to interpret values. */
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private Golden() {
    }

    /**
     * Compares a JSON body with {@code <name>.json}.
     *
     * @param name file name without extension
     * @param json the actual body
     */
    public static void assertJson(String name, String json) {
        // Jackson 3: readTree/writeValueAsString throw the unchecked JacksonException, no try/catch.
        JsonNode tree = MAPPER.readTree(json);
        assertMatches(name + ".json", MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(tree) + "\n");
    }

    /**
     * Compares text with the golden file {@code fileName}, or rewrites it in update mode.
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
                Files.writeString(file, normalised, StandardCharsets.UTF_8);
                return;
            }
            String expected = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertEquals(expected, normalised, "response drifted from " + file + " (run `make golden` if intended)");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
