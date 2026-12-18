package support;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * Captures what a demo {@code main} prints to standard output (stderr, where the SLF4J notice
 * goes, is left alone).
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class Stdout {

    /** A main method that may throw. */
    @FunctionalInterface
    public interface Main {
        void run() throws Exception;
    }

    private Stdout() {
    }

    public static synchronized String capture(Main main) {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
            System.setOut(capture);
            main.run();
        } catch (Exception e) {
            throw new IllegalStateException("demo failed", e);
        } finally {
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }
}
