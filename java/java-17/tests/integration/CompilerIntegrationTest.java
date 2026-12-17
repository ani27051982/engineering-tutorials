package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.InMemoryJavac;
import support.JavaProcess;

/**
 * Integration checks that run the real {@code javac} of this JDK 17 (through
 * {@code javax.tools.ToolProvider}): the compile-time rules that make sealed classes and pattern
 * switches useful can only be shown by code that does NOT compile, which cannot live in the main
 * build. Diagnostic codes are compared instead of message texts, because codes are stable.
 *
 * <p>The last test compiles and runs {@code samples/sealed-shapes/ShapesApp.java} end to end, the way a
 * reader would by hand with a preview feature.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CompilerIntegrationTest {

    @TempDir
    Path dir;

    /** JEP 409: a class that is not in the permits list cannot implement the sealed interface. */
    @Test
    void unlistedSubclassOfSealedTypeDoesNotCompile() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "Intruder",
                "public class Intruder {\n"
                        + "  sealed interface S permits A { }\n"
                        + "  static final class A implements S { }\n"
                        + "  static final class B implements S { }   // not permitted\n"
                        + "}", "--release", "17");
        assertFalse(result.success);
        assertTrue(result.codes.contains("compiler.err.cant.inherit.from.sealed"), result.toString());
    }

    /** JEP 409: every permitted subclass must say final, sealed or non-sealed. */
    @Test
    void permittedSubclassMustChooseAModifier() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "NoModifier",
                "public class NoModifier {\n"
                        + "  sealed interface S permits A { }\n"
                        + "  static class A implements S { }   // neither final, sealed nor non-sealed\n"
                        + "}", "--release", "17");
        assertFalse(result.success);
        assertTrue(result.codes.contains("compiler.err.non.sealed.sealed.or.final.expected"), result.toString());
    }

    /**
     * JEP 409: before 17 sealed classes were a preview. javac 17 asked for {@code --release 16}
     * refuses them as "not supported in -source 16" (only JDK 16 itself could enable that preview).
     */
    @Test
    void sealedNeedsPreviewOnRelease16() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "Old",
                "public class Old { sealed interface S permits A { } static final class A implements S { } }",
                "--release", "16");
        assertFalse(result.success);
        assertTrue(result.codes.contains("compiler.err.feature.not.supported.in.source.plural"), result.toString());
    }

    /** JEP 306: strictfp is now redundant, and -Xlint:strictfp says so. */
    @Test
    void strictfpIsReportedAsRedundant() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "Strict",
                "public class Strict { static strictfp double f(double x) { return x * 2; } }",
                "--release", "17", "-Xlint:strictfp");
        assertTrue(result.success, result.toString());
        assertTrue(result.codes.contains("compiler.warn.strictfp"), result.toString());
    }

    /** JEP 406 is a preview: without --enable-preview a pattern switch does not compile. */
    @Test
    void patternSwitchNeedsEnablePreview() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "NoPreview",
                "public class NoPreview { static String f(Object o) {\n"
                        + "  return switch (o) { case String s -> s; default -> \"?\"; }; } }",
                "--release", "17");
        assertFalse(result.success);
        assertTrue(result.codes.stream().anyMatch(c -> c.startsWith("compiler.err.preview.feature.disabled")),
                result.toString());
    }

    /** JEP 406: a pattern switch over a sealed type that misses a subtype is not exhaustive. */
    @Test
    void missingCaseOverSealedTypeIsAnError() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "Missing",
                "public class Missing {\n"
                        + "  sealed interface S permits A, B { }\n"
                        + "  record A() implements S { }\n"
                        + "  record B() implements S { }\n"
                        + "  static int f(S s) { return switch (s) { case A a -> 1; }; }   // B is missing\n"
                        + "}", "--release", "17", "--enable-preview");
        assertFalse(result.success);
        assertTrue(result.codes.contains("compiler.err.not.exhaustive"), result.toString());
    }

    /** JEP 406: a case that an earlier, more general case already covers is a dominance error. */
    @Test
    void dominatedCaseIsAnError() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "Dominated",
                "public class Dominated { static int f(Object o) {\n"
                        + "  return switch (o) { case CharSequence cs -> 1; case String s -> 2; default -> 3; }; } }",
                "--release", "17", "--enable-preview");
        assertFalse(result.success);
        assertTrue(result.codes.contains("compiler.err.pattern.dominated"), result.toString());
    }

    /** The sample program: compile with preview, run with preview, check the output. */
    @Test
    void sealedShapesSampleCompilesAndRuns() throws Exception {
        String source = new String(Files.readAllBytes(Paths.get("samples", "sealed-shapes", "ShapesApp.java")),
                StandardCharsets.UTF_8);
        InMemoryJavac.Result compiled = InMemoryJavac.compile(dir, "ShapesApp", source,
                "--release", "17", "--enable-preview", "-Xlint:-preview");
        assertTrue(compiled.success, compiled.toString());
        // Running a class compiled with preview features needs the same flag on the launcher.
        JavaProcess.Result run = JavaProcess.run("--enable-preview", "-cp", dir.toString(), "ShapesApp");
        assertEquals(0, run.exitCode, run.toString());
        assertEquals("Circle[radius=1.0] -> 3.14\nSquare[side=3.0] -> 9.00\nRectangle[width=2.0, height=5.0] -> 10.00\n",
                run.output.replace("\r\n", "\n"));
        // Without the flag the JVM refuses to load it.
        JavaProcess.Result refused = JavaProcess.run("-cp", dir.toString(), "ShapesApp");
        assertTrue(refused.output.contains("Preview features are not enabled"), refused.output);
    }
}
