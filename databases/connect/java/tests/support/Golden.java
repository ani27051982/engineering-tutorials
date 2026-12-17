package support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.Consumer;

/**
 * Golden-file helper for the regression suite: runs a demo, captures what it prints and compares
 * it with {@code databases/tests/regression/golden/<name>.txt}, next to the Python and Node.js
 * golden files of the same lessons.
 *
 * <p>Run {@code make golden} (system property {@code golden.update=true}) to rewrite the files after
 * an intended change, then review the diff.
 *
 * @author Animesh Kumar Dubey
 */
public final class Golden {

    /** databases/tests/regression/golden, relative to this module (surefire's working directory). */
    private static final Path DIR = Paths.get("..", "..", "tests", "regression", "golden");

    private Golden() {
    }

    /** Runs {@code demo} against an in-memory stream and returns everything it printed. */
    public static String capture(Consumer<PrintStream> demo) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            demo.accept(out);
        }
        // Normalise Windows line endings so the files compare the same on every OS.
        return bytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** Asserts that {@code actual} equals the golden file {@code name}.txt (or rewrites it in update mode). */
    public static void assertMatches(String name, String actual) {
        Path file = DIR.resolve(name + ".txt");
        try {
            if (Boolean.getBoolean("golden.update")) {
                Files.createDirectories(DIR);
                Files.writeString(file, actual);
                return;
            }
            assertTrue(Files.exists(file), "missing golden file " + file + " (run `make golden`)");
            assertEquals(Files.readString(file).replace("\r\n", "\n"), actual,
                    "demo output drifted from " + file + " (run `make golden` if intended)");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
