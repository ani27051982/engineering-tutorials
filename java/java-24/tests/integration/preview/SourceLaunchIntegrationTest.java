package integration.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.preview.simplesourcefiles.SimpleSourceFilesExample;
import com.tutorials.java24.support.JavaLauncher;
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
 * Integration tests that use the real launcher and compiler of JDK 24 for two language previews:
 * simple source files with instance main methods (JEP 495, fourth preview) and module import
 * declarations (JEP 494, second preview). Every javac and java call passes
 * {@code --enable-preview}; javac also needs {@code --release 24} (or {@code --source 24}) with it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SourceLaunchIntegrationTest {

    /** javac options for preview language features of exactly this release. */
    private static final List<String> PREVIEW_24 = List.of("--enable-preview", "--release", "24");

    @Test
    void simpleSourceFileRunsWithTheSourceLauncher() {
        JavaLauncher.Result result = SimpleSourceFilesExample.runSourceFile(Path.of("").toAbsolutePath(), SimpleSourceFilesExample.GREETING_SAMPLE);
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(List.of("Hello, simple source file!", "LTS releases: Java 21, Java 25", "implicit class: Greeting"),
                result.stdout().lines().toList());
    }

    @Test
    void instanceMainInANonPublicClassIsLaunched() {
        JavaLauncher.Result result = SimpleSourceFilesExample.runInstanceMainProgram();
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(List.of("Hello from an instance main method", "launched as an instance of InstanceMainProgram"),
                result.stdout().lines().toList());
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
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, PREVIEW_24, source);
        assertTrue(outcome.success(), outcome.diagnostics());

        assertEquals("(String[])", launch(out, "StaticWithout"));
        assertEquals("inherited (String[])", launch(out, "StaticOwn"));
        assertEquals("static (String[])", launch(out, "StaticWith"));
        assertEquals("static ()", launch(out, "OnlyWithout"));
    }

    /** Starts one class of {@code classPath} in a child JVM and returns what it printed. */
    private static String launch(Path classPath, String mainClass) {
        JavaLauncher.Result result = JavaLauncher.run("--enable-preview", "-cp", classPath.toString(), mainClass);
        assertEquals(0, result.exitCode(), result.stderr());
        return result.stdout();
    }

    @Test
    void implicitClassIsFinalAndInTheUnnamedPackage(@TempDir Path out) throws Exception {
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, PREVIEW_24, SimpleSourceFilesExample.GREETING_SAMPLE);
        assertTrue(outcome.success(), outcome.diagnostics());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {out.toUri().toURL()})) {
            Class<?> greeting = loader.loadClass("Greeting");
            assertTrue(Modifier.isFinal(greeting.getModifiers()), "implicit classes are final");
            assertEquals("", greeting.getPackageName());
        }
    }

    @Test
    void simpleSourceFileDoesNotCompileWithoutEnablePreview(@TempDir Path out) {
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, List.of("--release", "24"), SimpleSourceFilesExample.GREETING_SAMPLE);
        assertFalse(outcome.success());
        assertTrue(outcome.diagnostics().contains("preview"), outcome.diagnostics());
    }

    @Test
    void twoModuleImportsMakeListAmbiguous(@TempDir Path out) {
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, PREVIEW_24, Path.of("samples", "moduleimports", "Ambiguous.java"));
        assertFalse(outcome.success());
        assertTrue(outcome.diagnostics().contains("reference to List is ambiguous"), outcome.diagnostics());
    }

    @Test
    void singleTypeImportResolvesTheAmbiguity(@TempDir Path out) {
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, PREVIEW_24, Path.of("samples", "moduleimports", "Resolved.java"));
        assertTrue(outcome.success(), outcome.diagnostics());
    }

    @Test
    void onDemandImportAlsoShadowsModuleImportsSinceTheSecondPreview(@TempDir Path out) {
        SourceCompiler.Outcome outcome = SourceCompiler.compile(out, PREVIEW_24, Path.of("samples", "moduleimports", "ResolvedOnDemand.java"));
        assertTrue(outcome.success(), outcome.diagnostics());
    }
}
