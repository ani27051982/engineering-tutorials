package com.tutorials.java25.compactsource;

import com.tutorials.java25.support.JavaLauncher;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;

/**
 * Compact source files and instance main methods (JEP 512, standard in Java 25 after four
 * previews in 21-24): small programs no longer need a class declaration, {@code public static},
 * or {@code String[] args}, and the new {@code java.lang.IO} class prints and reads lines.
 *
 * <p>The problem it solves: "Hello, World" used to require five concepts (class, public, static,
 * void, arrays) before the first line of logic. Now a beginner writes {@code void main()} and
 * grows the program into a normal class later without rewriting it.
 *
 * <p>Both forms are shown for real:
 * <ul>
 *   <li>{@code samples/compact/Greeting.java}: a compact source file (no class declaration),
 *       launched with the source launcher {@code java Greeting.java};</li>
 *   <li>{@link InstanceMainProgram}: a normal class in this build whose entry point is an
 *       instance {@code void main()}, launched with {@code java -cp target/classes ...}.</li>
 * </ul>
 * Each launch is a child JVM on the same JDK (see {@link JavaLauncher}).
 *
 * @author Animesh Kumar Dubey
 */
public final class CompactSourceFilesExample {

    /** The compact source file shipped with this module, relative to the module folder. */
    public static final Path GREETING_SAMPLE = Path.of("samples", "compact", "Greeting.java");

    private CompactSourceFilesExample() {
    }

    /**
     * Name of the class the compiler declares implicitly for a compact source file: the file
     * name without {@code .java}. It is in the unnamed package and is final.
     *
     * @param sourceFile e.g. {@code Greeting.java}
     * @return e.g. {@code Greeting}
     * @throws IllegalArgumentException if the name does not end with .java
     */
    public static String implicitClassName(Path sourceFile) {
        String name = sourceFile.getFileName().toString();
        if (!name.endsWith(".java")) {
            throw new IllegalArgumentException("not a Java source file: " + name);
        }
        return name.substring(0, name.length() - ".java".length());
    }

    /**
     * Runs a source file with the source launcher: {@code java <file>}. No javac step and no
     * class files on disk: the launcher compiles in memory and runs the result.
     *
     * @param moduleDir folder the path is relative to (the module folder)
     * @param sourceFile the .java file to run
     * @return the child's exit code and output
     */
    public static JavaLauncher.Result runSourceFile(Path moduleDir, Path sourceFile) {
        return JavaLauncher.run(moduleDir, List.of(sourceFile.toString()));
    }

    /**
     * Runs {@link InstanceMainProgram} from the compiled classes, which exercises the new launch
     * protocol for an instance {@code main()} in a non-public class.
     *
     * @return the child's exit code and output
     */
    public static JavaLauncher.Result runInstanceMainProgram() {
        return JavaLauncher.run(Path.of("").toAbsolutePath(),
                List.of("-cp", JavaLauncher.currentClassPath(), InstanceMainProgram.class.getName()));
    }

    /**
     * Prints the walkthrough: launches both programs and echoes what they printed.
     * Deterministic: the programs print fixed text and no paths.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Compact source files and instance main methods (JEP 512, standard in Java 25) ==");
        out.println("implicit class for " + GREETING_SAMPLE.getFileName() + ": " + implicitClassName(GREETING_SAMPLE));
        JavaLauncher.Result compact = runSourceFile(Path.of("").toAbsolutePath(), GREETING_SAMPLE);
        out.println("java " + GREETING_SAMPLE.toString().replace('\\', '/') + "  (exit " + compact.exitCode() + ")");
        compact.stdout().lines().forEach(line -> out.println("  | " + line));
        JavaLauncher.Result instance = runInstanceMainProgram();
        out.println("java -cp target/classes " + InstanceMainProgram.class.getName() + "  (exit " + instance.exitCode() + ")");
        instance.stdout().lines().forEach(line -> out.println("  | " + line));
    }

    /**
     * Runs the demo on the console (from the module folder, so the samples path resolves).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
