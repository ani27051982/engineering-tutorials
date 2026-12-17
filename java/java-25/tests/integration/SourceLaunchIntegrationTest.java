package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java25.compactsource.CompactSourceFilesExample;
import com.tutorials.java25.support.JavaLauncher;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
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
