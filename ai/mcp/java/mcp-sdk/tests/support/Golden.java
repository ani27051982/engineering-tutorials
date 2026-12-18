package support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.tutorials.mcp.support.Json;

/**
 * Golden-file helper for the regression suite: compares text or JSON with a file in
 * {@code tests/regression/golden/}.
 *
 * <p>JSON is rendered canonically (keys sorted, indented) before comparing, so a golden file only
 * changes when the content changes. Run {@code make golden} ({@code -Dgolden.update=true}) to rewrite
 * the files after an intended change, then review the diff like any other code change.
 *
 * @author Animesh Kumar Dubey
 */
public final class Golden {

    private static final Path DIR = Path.of("tests", "regression", "golden");

    private Golden() {
    }

    /**
     * Asserts that text equals the golden file (or rewrites it in update mode).
     *
     * @param fileName file inside the golden folder
     * @param actual   produced text
     */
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
            assertThat(file).as("golden file missing: run `make golden`").exists();
            String expected = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertThat(normalised).as("output drifted from " + file + " (run `make golden` if intended)")
                    .isEqualTo(expected);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Asserts that lines equal the golden file.
     *
     * @param fileName file inside the golden folder
     * @param lines    produced lines
     */
    public static void assertLinesMatch(String fileName, List<String> lines) {
        assertMatches(fileName, String.join("\n", lines));
    }

    /**
     * Asserts that an object, serialised by the SDK's mapper, matches a golden JSON file.
     *
     * @param fileName file inside the golden folder
     * @param value    any protocol object, record, map or list
     */
    public static void assertJsonMatches(String fileName, Object value) {
        assertMatches(fileName, Json.pretty(value));
    }
}
