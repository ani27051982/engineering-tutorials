package com.tutorials.java22.preview.implicitclasses;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Implicitly declared classes and instance main methods (JEP 463, <strong>second PREVIEW in
 * Java 22</strong>; first previewed in Java 21 as "unnamed classes", JEP 445).
 *
 * <p>Goal: let a first program be {@code void main() { System.out.println("Hi"); }} without
 * {@code public class}, {@code static} or {@code String[]}. Changes in this second preview:
 * <ul>
 *   <li>"unnamed class" is now called an <em>implicitly declared class</em>; it still gets its name
 *       from the file, but cannot be referenced by name from other code;</li>
 *   <li>simpler launch protocol: the launcher picks {@code main(String[])} if there is one
 *       (static or instance), otherwise {@code main()}; the "static first" ranking is gone;</li>
 *   <li>an instance {@code main} needs a non-private no-arg constructor.</li>
 * </ul>
 * Implicit classes have no package, so the sample lives in {@code samples/implicitclasses/} and is
 * launched by {@code ImplicitClassLaunchPreviewTest}. Third preview in Java 23 (auto-imports
 * {@code java.io.IO}), final in Java 25.
 *
 * @author Animesh Kumar Dubey
 */
public final class ImplicitClassesExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 22 (second preview), JEP 463]";

    /** The sample file. */
    public static final Path SAMPLE = Path.of("samples", "implicitclasses", "HelloImplicit.java");

    private ImplicitClassesExample() {
    }

    /**
     * Command line that runs a preview source file on JDK 22.
     *
     * @param javaExecutable path of the java launcher
     * @param sourceFile the file
     * @param args program arguments
     * @return the command
     */
    public static List<String> launchCommand(String javaExecutable, Path sourceFile, String... args) {
        List<String> command = new ArrayList<>(List.of(javaExecutable, "--enable-preview", "--source", "22",
                sourceFile.toString()));
        command.addAll(List.of(args));
        return command;
    }

    /**
     * The Java 22 launch protocol, most preferred first.
     *
     * @return the candidates
     */
    public static List<String> launchProtocol() {
        return List.of(
                "main(String[] args)  static or instance, not private",
                "main()               static or instance, not private");
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Implicitly declared classes and instance main methods " + STATUS + " ==");
        out.println("run: " + String.join(" ", launchCommand("java", SAMPLE, "Duke")).replace('\\', '/'));
        out.println("launch protocol:");
        List<String> steps = launchProtocol();
        for (int i = 0; i < steps.size(); i++) {
            out.println("  " + (i + 1) + ". " + steps.get(i));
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
