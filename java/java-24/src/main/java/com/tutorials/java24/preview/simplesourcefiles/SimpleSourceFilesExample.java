package com.tutorials.java24.preview.simplesourcefiles;

import com.tutorials.java24.support.JavaLauncher;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;

/**
 * Simple source files and instance main methods (JEP 495, PREVIEW in Java 24, fourth preview;
 * standard in Java 25 as "compact source files", JEP 512).
 *
 * <p>The problem: a first program needed a class, {@code public static void main(String[] args)}
 * and {@code System.out.println}, five concepts before the first line of logic. With this
 * feature a beginner writes {@code void main() { println("Hi"); }} in a file and runs it.
 *
 * <p>Shown for real by launching child JVMs (both need {@code --enable-preview} on JDK 24):
 * <ul>
 *   <li>{@code samples/simple/Greeting.java} with the source launcher
 *       ({@code java --enable-preview --source 24 samples/simple/Greeting.java});</li>
 *   <li>{@link InstanceMainProgram}, a normal class with an instance {@code main()}.</li>
 * </ul>
 * [PREVIEW in Java 24, JEP 495]
 *
 * @author Animesh Kumar Dubey
 */
public final class SimpleSourceFilesExample {

    /** The simple source file shipped with this module. */
    public static final Path GREETING_SAMPLE = Path.of("samples", "simple", "Greeting.java");

    private SimpleSourceFilesExample() {
    }

    /**
     * Runs a simple source file with the source launcher; preview features require both
     * {@code --enable-preview} and {@code --source 24}.
     *
     * @param moduleDir folder the path is relative to
     * @param sourceFile the file to run
     * @return the child's result
     */
    public static JavaLauncher.Result runSourceFile(Path moduleDir, Path sourceFile) {
        return JavaLauncher.run(moduleDir, List.of("--enable-preview", "--source", "24", sourceFile.toString()));
    }

    /**
     * Launches {@link InstanceMainProgram} from the compiled classes.
     *
     * @return the child's result
     */
    public static JavaLauncher.Result runInstanceMainProgram() {
        return JavaLauncher.run(Path.of("").toAbsolutePath(),
                List.of("--enable-preview", "-cp", JavaLauncher.currentClassPath(), InstanceMainProgram.class.getName()));
    }

    /**
     * Prints the walkthrough: launches both programs and echoes their output.
     * [PREVIEW in Java 24, JEP 495]
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Simple source files and instance main methods [PREVIEW in Java 24, JEP 495] ==");
        JavaLauncher.Result simple = runSourceFile(Path.of("").toAbsolutePath(), GREETING_SAMPLE);
        out.println("java --enable-preview --source 24 samples/simple/Greeting.java  (exit " + simple.exitCode() + ")");
        simple.stdout().lines().forEach(line -> out.println("  | " + line));
        JavaLauncher.Result instance = runInstanceMainProgram();
        out.println("java --enable-preview -cp target/classes " + InstanceMainProgram.class.getName() + "  (exit " + instance.exitCode() + ")");
        instance.stdout().lines().forEach(line -> out.println("  | " + line));
    }

    /**
     * Runs the demo on the console (from the module folder, with --enable-preview).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
