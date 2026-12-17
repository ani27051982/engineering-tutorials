package support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Child-process helper for the integration suite: runs a command with the same JDK that runs the
 * tests and captures stdout and stderr separately.
 *
 * <p>Why the same JDK: preview features and JVM flags are tied to an exact release, so a test
 * that launches "java" from the PATH could silently test a different version. {@link #java()}
 * resolves {@code java.home}. {@code JAVA_TOOL_OPTIONS} is removed from the child's environment
 * because the JVM echoes it on stderr ("Picked up ...") and it may carry unrelated flags.
 *
 * @author Animesh Kumar Dubey
 */
public final class Processes {

    private Processes() {
    }

    /** What a finished process produced. */
    public record Result(int exitCode, String stdout, String stderr) {
    }

    /**
     * Path of the {@code java} launcher of the running JDK.
     *
     * @return absolute path as a string
     */
    public static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    /**
     * Builds a {@code java} command line: the launcher followed by {@code args}.
     *
     * @param args launcher arguments
     * @return the command
     */
    public static List<String> javaCommand(String... args) {
        List<String> command = new ArrayList<>();
        command.add(java());
        command.addAll(List.of(args));
        return command;
    }

    /**
     * Runs {@code command} in the module directory and waits up to 60 seconds.
     *
     * @param command the command and its arguments
     * @return exit code and captured output (line endings normalised to \n)
     * @throws IOException if the process cannot start
     * @throws InterruptedException if interrupted while waiting
     */
    public static Result run(List<String> command) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        Process process = builder.start();
        // Read both streams concurrently so a full stderr pipe cannot block the child.
        CompletableFuture<String> out = CompletableFuture.supplyAsync(() -> read(process.getInputStream()));
        CompletableFuture<String> err = CompletableFuture.supplyAsync(() -> read(process.getErrorStream()));
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("timed out: " + command);
        }
        return new Result(process.exitValue(), out.join(), err.join());
    }

    private static String read(InputStream stream) {
        try (stream) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
