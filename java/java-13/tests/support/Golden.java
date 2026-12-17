package support;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
 * Golden-file helper for the regression suite: runs a demo, captures what it prints and
 * compares it with {@code tests/regression/golden/<name>.txt}.
 *
 * <p>Every example class has a {@code demo(PrintStream)} method, so the output is captured
 * without touching {@code System.out} (which would make tests interfere with each other).
 * Run {@code make golden} (system property {@code golden.update=true}) to rewrite the files
 * after an intended change, then review the diff.
 *
 * @author Animesh Kumar Dubey
 */
public final class Golden {

    /** Folder that holds the expected outputs, relative to the module (surefire's working directory). */
    private static final Path DIR = Paths.get("tests", "regression", "golden");

    private Golden() {
    }

    /** Runs {@code demo} against an in-memory stream and returns everything it printed. */
    public static String capture(Consumer<PrintStream> demo) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        // autoflush so nothing is left in the PrintStream's buffer when we read the bytes
        try (PrintStream out = new PrintStream(bytes, true, "UTF-8")) {
            demo.accept(out);
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
        // Normalise Windows line endings so the files compare the same on every OS.
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** Asserts that {@code actual} equals the golden file {@code name}.txt (or rewrites it in update mode). */
    public static void assertMatches(String name, String actual) {
        Path file = DIR.resolve(name + ".txt");
        try {
            if (Boolean.getBoolean("golden.update")) {
                Files.createDirectories(DIR);
                Files.write(file, actual.getBytes(StandardCharsets.UTF_8));
                return;
            }
            String expected = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertEquals(expected, actual, "demo output drifted from " + file + " (run `make golden` if intended)");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
