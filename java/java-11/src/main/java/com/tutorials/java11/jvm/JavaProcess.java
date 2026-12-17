package com.tutorials.java11.jvm;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Starts a second JVM (the very same JDK that runs this code) and collects what it printed.
 *
 * <p>Several Java 11 features are not APIs at all but launcher or JVM features: single-file
 * source launch ({@code java Hello.java}), the experimental Epsilon and ZGC collectors, and so
 * on. The honest way to show them is to start {@code $JAVA_HOME/bin/java} with the right flags
 * and look at the result, which is what this helper does for the examples and the tests.
 *
 * <p>Two details make the result deterministic:
 * <ul>
 *   <li>The launcher is taken from {@code System.getProperty("java.home")}, so the child JVM is
 *       always the same version as the parent (never whatever {@code java} is first on PATH).</li>
 *   <li>The {@code JAVA_TOOL_OPTIONS} environment variable is removed for the child. When it is
 *       set (CI machines and proxies often set it) every JVM prints "Picked up JAVA_TOOL_OPTIONS"
 *       on stderr and may receive flags we did not ask for.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class JavaProcess {

    private JavaProcess() {
    }

    /**
     * What a finished child JVM left behind.
     *
     * <p>A small immutable value class (records only arrive as a preview in Java 14).
     */
    public static final class Result {
        private final int exitCode;
        private final String stdout;
        private final String stderr;

        /** Creates a result; the streams are stored with Windows line endings normalised. */
        public Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout.replace("\r\n", "\n");
            this.stderr = stderr.replace("\r\n", "\n");
        }

        /** The process exit code (0 means success). */
        public int exitCode() {
            return exitCode;
        }

        /** Everything the child wrote to standard output. */
        public String stdout() {
            return stdout;
        }

        /** Everything the child wrote to standard error (JVM warnings land here). */
        public String stderr() {
            return stderr;
        }
    }

    /** Path of the {@code java} launcher of the JDK that is running right now. */
    public static Path javaLauncher() {
        // java.home points at the JDK (or JRE) root since Java 9; bin/java sits inside it.
        String exe = System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", exe);
    }

    /**
     * Runs {@code java <args>} in {@code workingDir} and waits (at most 60 seconds) for it to finish.
     *
     * @param workingDir directory the child starts in (relative paths in {@code args} resolve there)
     * @param args       everything after the {@code java} word, e.g. {@code ["-version"]}
     * @return exit code plus captured stdout and stderr
     */
    public static Result run(Path workingDir, List<String> args) {
        List<String> command = new ArrayList<>();
        command.add(javaLauncher().toString());
        command.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(command).directory(workingDir.toFile());
        // See the class comment: keep the child's stderr free of "Picked up ..." noise.
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        builder.environment().remove("JDK_JAVA_OPTIONS");
        try {
            Process process = builder.start();
            // Read both pipes at the same time; reading one after the other can dead-lock when
            // the child fills the other pipe's OS buffer and blocks.
            CompletableFuture<String> out = CompletableFuture.supplyAsync(() -> drain(process.getInputStream()));
            CompletableFuture<String> err = CompletableFuture.supplyAsync(() -> drain(process.getErrorStream()));
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("child JVM did not finish within 60 seconds: " + command);
            }
            return new Result(process.exitValue(), out.join(), err.join());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for " + command, e);
        }
    }

    /** Convenience overload: {@code run(workingDir, List.of(args))}. */
    public static Result run(Path workingDir, String... args) {
        List<String> list = new ArrayList<>();
        Collections.addAll(list, args);
        return run(workingDir, list);
    }

    /** Reads a stream to the end as UTF-8 text. */
    private static String drain(InputStream in) {
        try (in) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            // InputStream.transferTo (Java 9) copies the whole stream in one call.
            in.transferTo(bytes);
            // ByteArrayOutputStream.toString(Charset) arrived in Java 10.
            return bytes.toString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
