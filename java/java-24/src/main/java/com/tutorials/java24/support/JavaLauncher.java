package com.tutorials.java24.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Starts a child {@code java} process on the very same JDK that runs the caller and captures what
 * it prints. Several Java 24 features are JVM switches or launcher behaviour (AOT class loading,
 * compact object headers, the Security Manager switch, Unsafe and JNI warnings), so the only
 * honest way to show them is to launch a JVM with the switch and look at the result.
 *
 * <p>Why a helper in the main code: the demos themselves launch child JVMs, and the tests reuse
 * the same code. It only uses {@link ProcessBuilder}, so it stays within "production code uses
 * only the JDK".
 *
 * <p>Two details matter for reproducible output:
 * <ul>
 *   <li>The launcher is {@code java.home/bin/java}, never the {@code java} on the PATH, which may
 *       be a different version.</li>
 *   <li>{@code JAVA_TOOL_OPTIONS} and {@code JDK_JAVA_OPTIONS} are removed from the child's
 *       environment: a JVM that sees them prints "Picked up JAVA_TOOL_OPTIONS" on stderr, and
 *       such options (for example {@code -XX:+IgnoreUnrecognizedVMOptions}) could silently change
 *       what a flag check proves.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class JavaLauncher {

    /** Upper bound for one child JVM; generous because CI machines can be slow. */
    private static final long TIMEOUT_SECONDS = 120;

    private JavaLauncher() {
    }

    /**
     * What a finished child JVM produced.
     *
     * @param exitCode the process exit status (0 = success)
     * @param stdout everything written to standard output, line endings normalised to \n
     * @param stderr everything written to standard error, line endings normalised to \n
     */
    public record Result(int exitCode, String stdout, String stderr) {

        /**
         * Convenience for assertions and demos: both streams together.
         *
         * @return stdout followed by stderr
         */
        public String allOutput() {
            return stdout + stderr;
        }
    }

    /**
     * Path of the {@code java} launcher of the JDK that runs this code.
     *
     * @return {@code <java.home>/bin/java}
     */
    public static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    /**
     * The class path of this module's compiled classes, so a child JVM can run an example's
     * {@code main}. Read from the running JVM, which works under Maven (target/classes) and
     * when a reader runs {@code java -cp target/classes ...} by hand.
     *
     * @return the current {@code java.class.path}
     */
    public static String currentClassPath() {
        return System.getProperty("java.class.path");
    }

    /**
     * Runs {@code java <arguments>} in the given working directory and waits for it.
     *
     * @param workingDirectory directory the child starts in (relative paths resolve against it)
     * @param arguments everything after the launcher, e.g. {@code ["-version"]}
     * @return exit code and captured output
     */
    public static Result run(Path workingDirectory, List<String> arguments) {
        List<String> command = new ArrayList<>();
        command.add(javaExecutable());
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command).directory(workingDirectory.toFile());
        // Keep the child clean: see the class comment.
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        builder.environment().remove("JDK_JAVA_OPTIONS");
        builder.environment().remove("_JAVA_OPTIONS");
        try {
            Process process = builder.start();
            // Drain both pipes concurrently; a child that fills one pipe while we block on the
            // other would otherwise dead-lock.
            CompletableFuture<String> out = CompletableFuture.supplyAsync(() -> readAll(process.getInputStream()));
            CompletableFuture<String> err = CompletableFuture.supplyAsync(() -> readAll(process.getErrorStream()));
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("child JVM did not finish in " + TIMEOUT_SECONDS + " s: " + command);
            }
            return new Result(process.exitValue(), out.join(), err.join());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for " + command, e);
        }
    }

    /**
     * Same as {@link #run(Path, List)} in the current directory.
     *
     * @param arguments everything after the launcher
     * @return exit code and captured output
     */
    public static Result run(String... arguments) {
        return run(Path.of("").toAbsolutePath(), List.of(arguments));
    }

    /** Reads a stream to the end as UTF-8 and normalises Windows line endings. */
    private static String readAll(InputStream in) {
        try (in) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            in.transferTo(bytes);
            return bytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
