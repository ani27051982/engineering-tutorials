package support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Starts a second JVM (the same JDK that runs the tests) and captures what it prints.
 *
 * <p>Some features can only be shown from a fresh JVM: a system property that is read once at
 * start-up ({@code file.encoding}), a command-line option ({@code --finalization=disabled}) or a
 * service provider that the JDK looks up exactly once. The child gets the module's compiled
 * classes on its class path and the same preview / incubator flags as this JVM, so preview
 * classes load there too.
 *
 * @author Animesh Kumar Dubey
 */
public final class Jvm {

    /** Output of a finished child JVM. */
    public static final class Result {
        /** Process exit code (0 = success). */
        public final int exitCode;
        /** Everything the child wrote to standard output. */
        public final String stdout;
        /** Everything the child wrote to standard error (the JDK may add "Picked up ..." lines). */
        public final String stderr;

        Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        /** Exit code and both streams, for assertion messages. */
        @Override
        public String toString() {
            return "exit=" + exitCode + "\n--- stdout\n" + stdout + "--- stderr\n" + stderr;
        }
    }

    private Jvm() {
    }

    /** Path of the {@code java} launcher of the JDK that runs this test. */
    public static String javaLauncher() {
        return Paths.get(System.getProperty("java.home"), "bin", "java").toString();
    }

    /**
     * The preview / incubator / native-access flags this JVM was started with, so a child JVM
     * can load the same classes. Empty when the module is built without previews.
     */
    public static List<String> inheritedFlags() {
        List<String> flags = new ArrayList<>();
        for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (arg.equals("--enable-preview") || arg.startsWith("--add-modules")
                    || arg.startsWith("--enable-native-access")) {
                flags.add(arg);
            }
        }
        return flags;
    }

    /** Class path entry for the module's compiled main classes ({@code target/classes}). */
    public static Path mainClasses() {
        return Paths.get("target", "classes").toAbsolutePath();
    }

    /**
     * Runs {@code java <inherited flags> <jvmArgs...>} and waits (up to 60 s) for it to finish.
     *
     * @param jvmArgs options, class path, main class and program arguments, in launcher order
     * @return exit code and captured output
     */
    public static Result run(String... jvmArgs) {
        List<String> command = new ArrayList<>();
        command.add(javaLauncher());
        command.addAll(inheritedFlags());
        command.addAll(Arrays.asList(jvmArgs));
        ProcessBuilder builder = new ProcessBuilder(command);
        try {
            Process process = builder.start();
            // Read both streams on separate threads so a chatty child cannot block on a full pipe.
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            Thread outPump = pump(process.getInputStream(), out);
            Thread errPump = pump(process.getErrorStream(), err);
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("child JVM timed out: " + command);
            }
            outPump.join();
            errPump.join();
            return new Result(process.exitValue(),
                    out.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"),
                    err.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Thread pump(InputStream in, ByteArrayOutputStream sink) {
        Thread t = new Thread(() -> {
            try (in) {
                in.transferTo(sink);
            } catch (IOException ignored) {
                // the child is gone; whatever was read so far is kept
            }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }
}
