package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.jvm.JavaProcess;
import com.tutorials.java11.sourcelaunch.SourceLaunchExample;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests for JEP 330: real {@code java Hello.java} launches with the same JDK that
 * runs the tests, from the java-11 folder.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SourceLaunchIntegrationTest {

    private final Path module = Path.of("").toAbsolutePath();

    /** A .java file runs directly and receives the arguments after the file name. */
    @Test
    void launchesSourceFileWithArguments() {
        JavaProcess.Result result = SourceLaunchExample.launch(module,
                SourceLaunchExample.sourceFileCommand(SourceLaunchExample.HELLO, "Ada", "Linus"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("Hello, Ada! (launched from source)\nHello, Linus! (launched from source)\n", result.stdout());
    }

    /** With no arguments the sample falls back to "world"; the second class in the file is used. */
    @Test
    void launchesWithoutArguments() {
        JavaProcess.Result result = SourceLaunchExample.launch(module,
                SourceLaunchExample.sourceFileCommand(SourceLaunchExample.HELLO));
        assertEquals("Hello, world! (launched from source)\n", result.stdout());
    }

    /** The shebang script (no .java ending) runs with --source 11; the #! line is ignored. */
    @Test
    void launchesShebangScript() throws Exception {
        assertTrue(Files.readString(module.resolve(SourceLaunchExample.SCRIPT))
                .startsWith("#!"), "the sample really starts with a shebang line");
        JavaProcess.Result result = SourceLaunchExample.launch(module,
                SourceLaunchExample.scriptCommand(SourceLaunchExample.SCRIPT, "Grace", "Barbara"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("HI GRACE FROM A SHEBANG SCRIPT\nHI BARBARA FROM A SHEBANG SCRIPT\n", result.stdout());
    }

    /** Without --source a non-.java file is treated as a class name and fails. */
    @Test
    void scriptWithoutSourceFlagFails() {
        JavaProcess.Result result = JavaProcess.run(module, SourceLaunchExample.SCRIPT.toString(), "x");
        assertNotEquals(0, result.exitCode());
    }

    /** A compile error stops the launch with a javac-style message and no program output. */
    @Test
    void compileErrorIsReported(@TempDir Path dir) throws Exception {
        Path broken = dir.resolve("Broken.java");
        Files.writeString(broken, "public class Broken { public static void main(String[] a) { int x = \"no\"; } }");
        JavaProcess.Result result = JavaProcess.run(dir, List.of(broken.getFileName().toString()));
        assertNotEquals(0, result.exitCode());
        assertTrue(result.stderr().contains("error:"), result.stderr());
        assertEquals("", result.stdout());
    }

    /** The launcher compiles in memory: no .class file appears next to the source. */
    @Test
    void writesNoClassFiles(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("Tiny.java"), "class Tiny { public static void main(String[] a) { System.out.print(6 * 7); } }");
        JavaProcess.Result result = JavaProcess.run(dir, "Tiny.java");
        assertEquals("42", result.stdout());
        assertFalse(Files.exists(dir.resolve("Tiny.class")));
    }
}
