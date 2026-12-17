package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.spi.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.InMemoryJavac;
import support.JavaProcess;

/**
 * Integration checks that need the compiler or a fresh JVM: javac's Java 16 rules for patterns
 * and value-based classes, the runtime diagnostic for synchronization on value-based objects,
 * opening a package with --add-opens, and jpackage as an in-process tool.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CompilerAndJvmIntegrationTest {

    @TempDir
    Path dir;

    /** JEP 394: pattern variables are no longer implicitly final. */
    @Test
    void patternVariableMayBeReassigned() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "Reassign",
                "public class Reassign { static String f(Object o) {\n"
                        + "  if (o instanceof String s) { s = s.trim(); return s; }\n"
                        + "  return \"\"; } }", "--release", "16");
        assertTrue(result.success, result.toString());
    }

    /** JEP 394: an instanceof pattern that can never fail is a compile-time error. */
    @Test
    void patternOnSupertypeIsAnError() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "AlwaysTrue",
                "public class AlwaysTrue { static int f(String text) {\n"
                        + "  if (text instanceof CharSequence cs) { return cs.length(); }\n"
                        + "  return 0; } }", "--release", "16");
        assertFalse(result.success);
        assertTrue(result.codes.contains("compiler.err.instanceof.pattern.no.subtype"), result.toString());
    }

    /** JEP 390: javac warns about synchronizing on a value-based class. */
    @Test
    void javacWarnsAboutSynchronizingOnInteger() {
        InMemoryJavac.Result result = InMemoryJavac.compile(dir, "SyncOnInteger",
                "public class SyncOnInteger { static void f() { Integer lock = 42;\n"
                        + "  synchronized (lock) { } } }", "--release", "16");
        assertTrue(result.success, result.toString());
        assertTrue(result.codes.contains("compiler.warn.attempt.to.synchronize.on.instance.of.value.based.class"),
                result.toString());
    }

    /** JEP 390: the JVM can log synchronization on value-based objects at run time. */
    @Test
    void jvmLogsSynchronizationOnValueBasedObjects() {
        InMemoryJavac.Result compiled = InMemoryJavac.compile(dir, "SyncMain",
                "public class SyncMain { public static void main(String[] a) { Integer lock = 42;\n"
                        + "  synchronized (lock) { System.out.println(\"inside\"); } } }");
        assertTrue(compiled.success, compiled.toString());
        // =2 logs a warning with a stack trace; =1 would abort the JVM with a fatal error.
        JavaProcess.Result run = JavaProcess.run("-XX:+UnlockDiagnosticVMOptions",
                "-XX:DiagnoseSyncOnValueBasedClasses=2", "-cp", dir.toString(), "SyncMain");
        assertEquals(0, run.exitCode, run.toString());
        assertTrue(run.output.contains("Synchronizing on object"), run.output);
        assertTrue(run.output.contains("java.lang.Integer"), run.output);
        assertTrue(run.output.contains("inside"), run.output);
    }

    /** JEP 396: --add-opens is the supported way to re-open a package for deep reflection. */
    @Test
    void addOpensReopensJavaLang() {
        JavaProcess.Result closed = JavaProcess.runMain("com.tutorials.java16.encapsulation.EncapsulationExample");
        JavaProcess.Result opened = JavaProcess.runMain("com.tutorials.java16.encapsulation.EncapsulationExample",
                "--add-opens", "java.base/java.lang=ALL-UNNAMED");
        assertTrue(closed.output.contains("String.value trySetAccessible()  = false"), closed.output);
        assertTrue(opened.output.contains("String.value trySetAccessible()  = true"), opened.output);
        assertTrue(opened.output.contains("setAccessible(true) -> accessible"), opened.output);
    }

    /** JEP 392: jpackage is a standard tool, callable in-process through ToolProvider. */
    @Test
    void jpackageIsAvailableAsATool() {
        Optional<ToolProvider> jpackage = ToolProvider.findFirst("jpackage");
        assumeTrue(jpackage.isPresent(), "this runtime was built without jdk.jpackage");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        int exit = jpackage.get().run(out, out, "--version");
        assertEquals(0, exit);
        // jpackage --version prints the JDK version, e.g. "16.0.2" or "17.0.9".
        String version = bytes.toString(StandardCharsets.UTF_8).trim();
        assertTrue(version.startsWith(String.valueOf(Runtime.version().feature())), version);
    }
}
