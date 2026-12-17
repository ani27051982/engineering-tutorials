package com.tutorials.java11.sourcelaunch;

import com.tutorials.java11.jvm.JavaProcess;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Launching single-file source-code programs (JEP 330, Java 11): {@code java Hello.java}.
 *
 * <p>Until Java 11 running even a tiny program took two steps: {@code javac Hello.java} and then
 * {@code java Hello}. Now the {@code java} launcher accepts a source file directly. It compiles
 * the file in memory (nothing is written to disk) and runs the {@code main} method of the first
 * top-level class in the file. Everything after the file name becomes {@code args}.
 *
 * <p>Rules worth knowing:
 * <ul>
 *   <li>Exactly one source file; it may contain several classes, but it cannot use classes from
 *       other source files (compiled jars on {@code --class-path} are fine).</li>
 *   <li>A file that does not end in {@code .java} needs {@code --source N}. Together with a
 *       first line like {@code #!/usr/bin/env -S java --source 11} this gives "shebang" scripts
 *       on Unix: the launcher ignores the {@code #!} line.</li>
 *   <li>Compile errors are reported and the program does not run (exit code 1).</li>
 * </ul>
 * The samples live in {@code samples/sourcelaunch}; this class builds the command lines and runs
 * them with the same JDK.
 *
 * <p>Status: Standard (JEP 330, launcher feature).
 *
 * @author Animesh Kumar Dubey
 */
public final class SourceLaunchExample {

    /** The sample program, relative to the java-11 folder. */
    public static final Path HELLO = Path.of("samples", "sourcelaunch", "Hello.java");

    /** The shebang script (no .java ending), relative to the java-11 folder. */
    public static final Path SCRIPT = Path.of("samples", "sourcelaunch", "greet");

    private SourceLaunchExample() {
    }

    /** Arguments for {@code java Hello.java args...} (a .java file: no flag needed). */
    public static List<String> sourceFileCommand(Path source, String... programArgs) {
        List<String> command = new ArrayList<>();
        command.add(source.toString());
        command.addAll(List.of(programArgs));
        return command;
    }

    /** Arguments for a script without the .java ending: {@code java --source 11 script args...}. */
    public static List<String> scriptCommand(Path script, String... programArgs) {
        List<String> command = new ArrayList<>();
        command.add("--source");
        command.add("11");
        command.addAll(sourceFileCommand(script, programArgs));
        return command;
    }

    /** Runs a launcher command in {@code moduleDir} and returns the child process result. */
    public static JavaProcess.Result launch(Path moduleDir, List<String> command) {
        return JavaProcess.run(moduleDir, command);
    }

    /** Prints the walkthrough; launches the samples when run from the java-11 folder. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11, JEP 330] launch single-file source-code programs");
        out.println("command: java " + String.join(" ", sourceFileCommand(HELLO, "Ada", "Linus")));
        out.println("command: java " + String.join(" ", scriptCommand(SCRIPT, "Grace")));
        Path here = Path.of("").toAbsolutePath();
        if (!Files.exists(here.resolve(HELLO))) {
            out.println("(run from the java-11 folder to launch the samples)");
            return;
        }
        JavaProcess.Result hello = launch(here, sourceFileCommand(HELLO, "Ada", "Linus"));
        out.print("Hello.java printed:\n" + hello.stdout());
        JavaProcess.Result script = launch(here, scriptCommand(SCRIPT, "Grace"));
        out.print("greet script printed:\n" + script.stdout());
        out.println("no Hello.class was written: " + !Files.exists(here.resolve("samples/sourcelaunch/Hello.class")));
    }

    /** Runs the demo on the console (from the java-11 folder). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
