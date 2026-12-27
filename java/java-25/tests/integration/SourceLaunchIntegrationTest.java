package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java25.compactsource.CompactSourceFilesExample;
import com.tutorials.java25.support.JavaLauncher;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.SourceCompiler;

/**
 * Integration tests that use the real launcher and compiler: a compact source file run with the
 * source launcher, an instance main launched from the class path, the implicit class inspected
 * after javac, and the module-import ambiguity rule (JEPs 511 and 512).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SourceLaunchIntegrationTest {

    @Test
    void compactSourceFileRunsWithTheSourceLauncher() {
        JavaLauncher.Result result = CompactSourceFilesExample.runSourceFile(Path.of("").toAbsolutePath(), CompactSourceFilesExample.GREETING_SAMPLE);
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(List.of("Hello, compact source file!", "LTS releases: Java 21, Java 25", "implicit class: Greeting"),
                result.stdout().lines().toList());
    }

    @Test
    void instanceMainInANonPublicClassIsLaunched() {
        JavaLauncher.Result result = CompactSourceFilesExample.runInstanceMainProgram();
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().startsWith("Hello from an instance main method"));
    }

    @Test
    void mainWithArgumentsWinsOverMainWithoutStaticOrNot(@TempDir Path dir) throws Exception {
        // The first two classes tell the two orders apart: "static methods first" (the Java 21 preview)
        // would start with their static main(). Since Java 22 only the parameter counts.
        Path source = dir.resolve("Mains.java");
        Files.writeString(source, """
                class StaticWithout { static void main() { System.out.print("()"); }
                                      void main(String[] args) { System.out.print("(String[])"); } }
                class InheritedWith { void main(String[] args) { System.out.print("inherited (String[])"); } }
                class StaticOwn extends InheritedWith { static void main() { System.out.print("own ()"); } }
                class StaticWith { static void main(String[] args) { System.out.print("static (String[])"); }
                                   void main() { System.out.print("()"); } }
                class OnlyWithout { static void main() { System.out.print("static ()"); } }
                """);
        Path out = dir.resolve("out");
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, List.of(), source);
        assertTrue(outcome.success(), outcome.diagnostics());

        assertEquals("(String[])", launch(out, "StaticWithout"));
        assertEquals("inherited (String[])", launch(out, "StaticOwn"));
        assertEquals("static (String[])", launch(out, "StaticWith"));
        assertEquals("static ()", launch(out, "OnlyWithout"));
    }

    /** Starts one class of {@code classPath} in a child JVM and returns what it printed. */
    private static String launch(Path classPath, String mainClass) {
        JavaLauncher.Result result = JavaLauncher.run("-cp", classPath.toString(), mainClass);
        assertEquals(0, result.exitCode(), result.stderr());
        return result.stdout();
    }

    @Test
    void implicitClassIsFinalAndInTheUnnamedPackage(@TempDir Path out) throws Exception {
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, List.of(), CompactSourceFilesExample.GREETING_SAMPLE);
        assertTrue(outcome.success(), outcome.diagnostics());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {out.toUri().toURL()})) {
            Class<?> greeting = loader.loadClass("Greeting");
            assertTrue(Modifier.isFinal(greeting.getModifiers()), "implicit classes are final");
            assertEquals("", greeting.getPackageName());
            // The helper method and field became ordinary (package-private) instance members,
            // so reflection from another package needs setAccessible.
            var constructor = greeting.getDeclaredConstructor();
            constructor.setAccessible(true);
            var greet = greeting.getDeclaredMethod("greet", String.class);
            greet.setAccessible(true);
            assertEquals("Hello, x!", greet.invoke(constructor.newInstance(), "x"));
        }
    }

    @Test
    void twoModuleImportsMakeListAmbiguous(@TempDir Path out) {
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, List.of(), Path.of("samples", "moduleimports", "Ambiguous.java"));
        assertFalse(outcome.success());
        assertTrue(outcome.diagnostics().contains("reference to List is ambiguous"), outcome.diagnostics());
    }

    @Test
    void singleTypeImportResolvesTheAmbiguity(@TempDir Path out) {
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, List.of(), Path.of("samples", "moduleimports", "Resolved.java"));
        assertTrue(outcome.success(), outcome.diagnostics());
    }
}
