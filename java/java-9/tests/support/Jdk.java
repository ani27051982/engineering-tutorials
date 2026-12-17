package support;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Test helper that drives the JDK's own tools: javac through {@link ToolProvider} and child
 * {@code java} processes through {@link ProcessBuilder}, always from the same installation that
 * runs the tests ({@code java.home}), so a JDK 9 CI run checks JDK 9 behaviour.
 *
 * <p>Integration tests use it to compile the {@code samples/} trees (modules, multi-release jar
 * sources, small language snippets) and to launch JVMs with tooling flags.
 *
 * @author Animesh Kumar Dubey
 */
public final class Jdk {

    private Jdk() {
    }

    /** Result of a tool or process run: exit code plus everything it printed. */
    public static final class Result {
        /** Exit code (0 = success). */
        public final int exitCode;
        /** Combined standard output and error. */
        public final String output;

        Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }

        @Override
        public String toString() {
            return "exit=" + exitCode + "\n" + output;
        }
    }

    /**
     * Runs javac in-process with the given arguments.
     *
     * @param args javac command-line arguments
     * @return exit code and diagnostics
     */
    public static Result javac(List<String> args) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("tests need a JDK, not a JRE");
        }
        StringWriter diagnostics = new StringWriter();
        // JavaCompiler implements javax.tools.Tool; run(...) takes streams, so route both to a buffer.
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int code = compiler.run(null, buf, buf, args.toArray(new String[0]));
        diagnostics.write(new String(buf.toByteArray(), StandardCharsets.UTF_8));
        return new Result(code, diagnostics.toString());
    }

    /**
     * Writes one Java source file into a fresh temp folder and compiles it.
     *
     * @param dir working folder (a JUnit @TempDir)
     * @param className public class name, also the file name
     * @param source the source text
     * @param options extra javac options, e.g. "--release", "9"
     * @return the javac result
     * @throws IOException if the file cannot be written
     */
    public static Result compileSnippet(Path dir, String className, String source, String... options) throws IOException {
        Path src = dir.resolve("src-" + className);
        Files.createDirectories(src);
        Path file = src.resolve(className + ".java");
        Files.write(file, source.getBytes(StandardCharsets.UTF_8));
        List<String> args = new ArrayList<>(Arrays.asList(options));
        args.add("-d");
        args.add(dir.resolve("out-" + className).toString());
        args.add(file.toString());
        return javac(args);
    }

    /**
     * Lists every .java file under a folder, as strings for a javac argument list.
     *
     * @param root folder to scan
     * @return sorted file paths
     * @throws IOException if the folder cannot be read
     */
    public static List<String> javaFiles(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(p -> p.toString().endsWith(".java")).map(Path::toString).sorted().collect(Collectors.toList());
        }
    }

    /**
     * Launches {@code java.home/bin/java} with the given arguments and waits for it.
     *
     * @param args JVM options, then main class / -m / -jar and program arguments
     * @return exit code and combined output
     * @throws IOException if the process cannot start
     * @throws InterruptedException if interrupted while waiting
     */
    public static Result java(String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        cmd.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        // The build machine may set JAVA_TOOL_OPTIONS; the child would print "Picked up ..." first.
        pb.environment().remove("JAVA_TOOL_OPTIONS");
        Process p = pb.start();
        String out = readAll(p.getInputStream());
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new IllegalStateException("child JVM timed out: " + cmd);
        }
        return new Result(p.exitValue(), out.replace("\r\n", "\n"));
    }

    private static String readAll(InputStream in) throws IOException {
        // InputStream.readAllBytes is itself a Java 9 addition.
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }

    /**
     * Joins paths with the platform path separator, for --module-path / -cp values.
     *
     * @param paths the entries
     * @return a path list string
     */
    public static String pathList(Path... paths) {
        return Arrays.stream(paths).map(Path::toString).collect(Collectors.joining(File.pathSeparator));
    }

    /**
     * Renders a throwable's stack trace, for assertion messages.
     *
     * @param t the throwable
     * @return its stack trace text
     */
    public static String stackTrace(Throwable t) {
        StringWriter w = new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        return w.toString();
    }
}
