package com.tutorials.java23.preview.implicitclasses;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Implicitly declared classes and instance main methods (JEP 477, <strong>third PREVIEW in
 * Java 23</strong>; JEP 445 in 21, JEP 463 in 22, final in Java 25 as JEP 512).
 *
 * <p>Goal: a first program should be as short as {@code void main() { println("Hello"); }}, with no
 * {@code public class}, {@code static}, {@code String[]} or {@code System.out}, and should grow
 * into a normal class without rewriting. What the third preview adds:
 * <ul>
 *   <li>a new class {@code java.io.IO} (preview API) with static {@code println(Object)},
 *       {@code print(Object)} and {@code readln(String)}, which every implicitly declared class
 *       imports automatically ({@code println("hi")} just works);</li>
 *   <li>every implicitly declared class also imports the whole {@code java.base} module, as if it
 *       began with {@code import module java.base;} (JEP 476), so {@code List}, {@code Map},
 *       {@code Path}, ... need no imports.</li>
 * </ul>
 * Unchanged from 22: the class is named after the file and cannot be referenced by name; the
 * launcher prefers {@code main(String[])} over {@code main()}, static or instance; an instance
 * {@code main} needs a non-private no-arg constructor.
 *
 * <p>Implicit classes have no package, so the sample lives in {@code samples/implicitclasses/} and
 * is launched by {@code ImplicitClassLaunchPreviewTest} with the source launcher. Note: in Java 25
 * the class moved to {@code java.lang.IO} and is no longer imported implicitly, so the sample is
 * tied to Java 23.
 *
 * @author Animesh Kumar Dubey
 */
public final class ImplicitClassesExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 23 (third preview), JEP 477]";

    /** The sample file. */
    public static final Path SAMPLE = Path.of("samples", "implicitclasses", "Greetings.java");

    private ImplicitClassesExample() {
    }

    /**
     * Command line that runs a preview source file on JDK 23 with the source launcher.
     *
     * @param javaExecutable path of the java launcher
     * @param sourceFile the file
     * @param args program arguments
     * @return the command
     */
    public static List<String> launchCommand(String javaExecutable, Path sourceFile, String... args) {
        // --source 23 is required with --enable-preview in source-file mode: previews are only
        // enabled for exactly the running release.
        List<String> command = new ArrayList<>(List.of(javaExecutable, "--enable-preview", "--source", "23",
                sourceFile.toString()));
        command.addAll(List.of(args));
        return command;
    }

    /**
     * What an implicitly declared class gets for free, compared with an ordinary class.
     *
     * @return one line per implicit import or rule
     */
    public static List<String> implicitImports() {
        return List.of(
                "import static java.io.IO.*;     println, print, readln (new in 23)",
                "import module java.base;        List, Map, Path, Stream, ... (new in 23)",
                "final class <FileName> { ... }  fields and methods become members");
    }

    /**
     * The launch protocol, most preferred first (unchanged from Java 22).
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
        out.println("run: " + String.join(" ", launchCommand("java", SAMPLE, "Ada", "Duke")).replace('\\', '/'));
        out.println("implicitly added:");
        implicitImports().forEach(line -> out.println("  " + line));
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
