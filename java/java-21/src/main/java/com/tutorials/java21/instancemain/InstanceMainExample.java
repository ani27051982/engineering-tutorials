package com.tutorials.java21.instancemain;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Unnamed classes and instance main methods (JEP 445, <strong>PREVIEW in Java 21</strong>):
 * a beginner's first program can be just {@code void main() { System.out.println("Hi"); }}.
 *
 * <p>The classic hello-world forces newcomers to meet {@code public}, {@code class},
 * {@code static}, {@code String[]} before printing a line. Java 21 (preview) relaxes this:
 * <ul>
 *   <li><em>instance main methods</em>: {@code main} may be non-static, non-public and may omit the
 *       {@code String[]} parameter; the launcher then creates an instance first;</li>
 *   <li><em>unnamed classes</em>: a source file may contain methods and fields without a class
 *       declaration; the compiler supplies a final class named after the file.</li>
 * </ul>
 * Launch order when several candidates exist: {@code static main(String[])}, then
 * {@code static main()}, then instance {@code main(String[])}, then instance {@code main()}.
 *
 * <p>This cannot live in the Maven build (an unnamed class has no package), so the real examples
 * are in {@code samples/instancemain/} and the integration test launches them with the
 * single-file source launcher. This class builds those command lines.
 * Renamed "implicitly declared classes" in Java 22 (JEP 463); final in Java 25 (JEP 512).
 *
 * @author Animesh Kumar Dubey
 */
public final class InstanceMainExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 21, JEP 445]";

    /** Folder holding the sample sources, relative to the module. */
    public static final Path SAMPLES = Path.of("samples", "instancemain");

    private InstanceMainExample() {
    }

    /**
     * Builds the command that runs a preview source file directly (no separate javac step).
     *
     * @param javaExecutable path to the {@code java} launcher
     * @param sourceFile the .java file
     * @param args program arguments
     * @return the full command line
     */
    public static List<String> launchCommand(String javaExecutable, Path sourceFile, String... args) {
        List<String> command = new ArrayList<>();
        command.add(javaExecutable);
        // Source-file mode with preview features needs BOTH flags: --source names the exact release.
        command.add("--enable-preview");
        command.add("--source");
        command.add("21");
        command.add(sourceFile.toString());
        command.addAll(List.of(args));
        return command;
    }

    /**
     * The order in which the launcher looks for an entry point (JEP 445).
     *
     * @return the candidates, most preferred first
     */
    public static List<String> mainMethodLookupOrder() {
        return List.of(
                "static void main(String[] args)",
                "static void main()",
                "void main(String[] args)  (instance; needs a non-private no-arg constructor)",
                "void main()               (instance)");
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Unnamed classes and instance main methods " + STATUS + " ==");
        out.println("run: " + String.join(" ",
                launchCommand("java", SAMPLES.resolve("HelloUnnamed.java"))).replace('\\', '/'));
        out.println("main method lookup order:");
        List<String> order = mainMethodLookupOrder();
        for (int i = 0; i < order.size(); i++) {
            out.println("  " + (i + 1) + ". " + order.get(i));
        }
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
