package com.tutorials.java24.newapis;

import com.tutorials.java24.support.JavaLauncher;
import java.io.IOException;
import java.io.PrintStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.time.Duration;

/**
 * Smaller API additions of Java 24 (no JEP):
 * <ul>
 *   <li>{@link Reader#of(CharSequence)}: a Reader over any CharSequence (String, StringBuilder,
 *       CharBuffer) without {@code new StringReader(s.toString())}. The returned reader is not
 *       synchronized, so it is faster than StringReader for single-threaded use.</li>
 *   <li>{@link Process#waitFor(Duration)}: wait for a child process with a {@link Duration}
 *       instead of a long plus a TimeUnit.</li>
 * </ul>
 * Other Java 24 changes without new API (Unicode 16, CLDR 46, TLS_RSA suites disabled...) are
 * listed in the README.
 *
 * @author Animesh Kumar Dubey
 */
public final class NewApisExample {

    private NewApisExample() {
    }

    /**
     * Counts the characters of a CharSequence by reading it through {@link Reader#of}.
     *
     * @param text any CharSequence
     * @return number of chars read
     */
    public static int charsReadThroughReader(CharSequence text) {
        try (Reader reader = Reader.of(text)) {
            char[] buffer = new char[4];
            int total = 0;
            for (int n; (n = reader.read(buffer)) != -1; ) {
                total += n;
            }
            return total;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Shows that a Reader made by {@code Reader.of} refuses use after close.
     *
     * @return the exception's simple name
     */
    public static String readAfterClose() {
        Reader reader = Reader.of("abc");
        try {
            reader.close();
            reader.read();
            return "no exception";
        } catch (IOException e) {
            return e.getClass().getSimpleName();
        }
    }

    /**
     * Starts {@code java -version} and waits with a Duration.
     *
     * @param timeout how long to wait
     * @return "exited 0" or "still running"
     */
    public static String waitForJavaVersion(Duration timeout) {
        ProcessBuilder builder = new ProcessBuilder(JavaLauncher.javaExecutable(), "-version")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        try {
            Process process = builder.start();
            if (process.waitFor(timeout)) { // the Java 24 overload
                return "exited " + process.exitValue();
            }
            process.destroyForcibly();
            return "still running";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Reader.of(CharSequence) and Process.waitFor(Duration) (Java 24) ==");
        out.println("Reader.of(new StringBuilder(\"gatherers\")) read " + charsReadThroughReader(new StringBuilder("gatherers")) + " chars");
        out.println("read after close -> " + readAfterClose());
        out.println("java -version, waitFor(Duration.ofMinutes(2)) -> " + waitForJavaVersion(Duration.ofMinutes(2)));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
