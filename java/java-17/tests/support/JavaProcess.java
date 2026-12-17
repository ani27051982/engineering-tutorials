package support;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Test helper that starts a child JVM of the SAME version as the one running the tests and
 * collects its exit code and combined output.
 *
 * <p>Used by the integration and regression tests that check JVM flags (garbage collectors,
 * removed options) or launch an example class in a fresh JVM. The child gets
 * {@code JAVA_TOOL_OPTIONS} removed from its environment: some machines set it, and the JVM then
 * prints "Picked up JAVA_TOOL_OPTIONS" and may apply flags (such as IgnoreUnrecognizedVMOptions)
 * that would hide exactly the behaviour being tested.
 *
 * @author Animesh Kumar Dubey
 */
public final class JavaProcess {

    /** Exit code and everything the child printed on stdout and stderr. */
    public static final class Result {
        /** The process exit code. */
        public final int exitCode;
        /** stdout and stderr, interleaved as the child wrote them. */
        public final String output;

        Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }

        @Override
        public String toString() {
            return "exit " + exitCode + ":\n" + output;
        }
    }

    private JavaProcess() {
    }

    /**
     * Path of the {@code java} launcher of the running JDK.
     *
     * @return {@code ${java.home}/bin/java}
     */
    public static Path javaLauncher() {
        return Paths.get(System.getProperty("java.home"), "bin", "java");
    }

    /**
     * Runs {@code java <args>} and waits up to 60 seconds.
     *
     * @param args arguments for the launcher
     * @return exit code and output
     */
    public static Result run(String... args) {
        List<String> command = new ArrayList<>();
        command.add(javaLauncher().toString());
        command.addAll(Arrays.asList(args));
        return runCommand(command);
    }

    /**
     * Runs one of this module's main classes (from target/classes) in a fresh JVM with preview features enabled (the
     * module is compiled with --enable-preview, so the child needs the flag as well).
     *
     * @param mainClass fully qualified class name
     * @param jvmArgs   extra JVM options placed before the class name
     * @return exit code and output
     */
    public static Result runMain(String mainClass, String... jvmArgs) {
        return runMain(mainClass, jvmArgs, new String[0]);
    }

    /**
     * Like {@link #runMain(String, String...)}, but also passes program arguments after the class name.
     *
     * @param mainClass   fully qualified class name
     * @param jvmArgs     extra JVM options placed before the class name
     * @param programArgs arguments for {@code main(String[])}
     * @return exit code and output
     */
    public static Result runMain(String mainClass, String[] jvmArgs, String... programArgs) {
        List<String> command = new ArrayList<>();
        command.add(javaLauncher().toString());
        command.add("--enable-preview");
        command.addAll(Arrays.asList(jvmArgs));
        command.add("-cp");
        // Surefire runs with the module folder as working directory, so this is the main output.
        command.add(Paths.get("target", "classes").toString());
        command.add(mainClass);
        command.addAll(Arrays.asList(programArgs));
        return runCommand(command);
    }

    /**
     * Runs an arbitrary command.
     *
     * @param command program and arguments
     * @return exit code and output
     */
    public static Result runCommand(List<String> command) {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        try {
            Process process = builder.start();
            byte[] bytes;
            try (InputStream in = process.getInputStream()) {
                bytes = in.readAllBytes();
            }
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("child JVM did not finish: " + command);
            }
            return new Result(process.exitValue(), new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
