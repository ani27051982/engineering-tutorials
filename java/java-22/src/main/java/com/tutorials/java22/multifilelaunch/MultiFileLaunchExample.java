package com.tutorials.java22.multifilelaunch;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Launch multi-file source-code programs (JEP 458, <strong>standard in Java 22</strong>, launcher
 * feature): {@code java Main.java} now compiles the other source files that {@code Main} uses,
 * found in the same source tree, without a separate {@code javac} step or a build tool.
 *
 * <p>Java 11 (JEP 330) let you run a single file directly. As soon as a small program grew a second
 * file you had to switch to {@code javac -d out *.java && java -cp out Main}, or to Maven/Gradle.
 * Java 22 closes that gap: the launcher compiles files on demand, in memory, rooted at the
 * directory implied by the launched file's package (like {@code javac -sourcepath}).
 * Libraries can be added with {@code --class-path}.
 *
 * <p>Pure tooling: there is nothing to call from Java code. The real samples are in
 * {@code samples/multifile/} (unnamed package) and {@code samples/multifile-packages/} (packages);
 * {@code MultiFileLaunchIntegrationTest} runs them. This class builds and explains the command lines.
 *
 * @author Animesh Kumar Dubey
 */
public final class MultiFileLaunchExample {

    /** Sample in the unnamed package. */
    public static final Path SIMPLE_MAIN = Path.of("samples", "multifile", "Main.java");

    /** Sample in packages: the source root is {@code samples/multifile-packages}. */
    public static final Path PACKAGED_MAIN = Path.of("samples", "multifile-packages", "com", "example", "app", "App.java");

    private MultiFileLaunchExample() {
    }

    /**
     * The command that runs a multi-file program from source.
     *
     * @param javaExecutable path of the java launcher (22 or newer)
     * @param mainSource the file holding {@code main}
     * @param args program arguments
     * @return the command
     */
    public static List<String> launchCommand(String javaExecutable, Path mainSource, String... args) {
        List<String> command = new ArrayList<>();
        command.add(javaExecutable);
        command.add(mainSource.toString()); // no javac, no -cp: the launcher compiles what it needs
        command.addAll(List.of(args));
        return command;
    }

    /**
     * Works out the source root the launcher will use: the launched file's directory, minus one
     * level per package name segment.
     *
     * @param mainSource path of the launched file
     * @param packageName its package ("" for the unnamed package)
     * @return the source root directory
     * @throws IllegalArgumentException if the path does not end with the package directories
     */
    public static Path sourceRoot(Path mainSource, String packageName) {
        Path dir = mainSource.getParent();
        if (packageName.isEmpty()) {
            return dir;
        }
        String[] parts = packageName.split("\\.");
        for (int i = parts.length - 1; i >= 0; i--) {
            if (dir == null || !dir.getFileName().toString().equals(parts[i])) {
                throw new IllegalArgumentException(mainSource + " is not in a folder matching package " + packageName);
            }
            dir = dir.getParent();
        }
        return dir;
    }

    /**
     * Prints the walkthrough (paths use forward slashes on every OS).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Launch multi-file source-code programs (standard in Java 22, JEP 458) ==");
        out.println("run: " + String.join(" ", launchCommand("java", SIMPLE_MAIN, "Ada")).replace('\\', '/'));
        out.println("source root: " + sourceRoot(SIMPLE_MAIN, "").toString().replace('\\', '/'));
        out.println("run: " + String.join(" ", launchCommand("java", PACKAGED_MAIN)).replace('\\', '/'));
        out.println("source root: " + sourceRoot(PACKAGED_MAIN, "com.example.app").toString().replace('\\', '/'));
        out.println("Java 21 would fail with 'cannot find symbol' for the second file; Java 22 compiles it on demand.");
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
