package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java25.support.JavaLauncher;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.SourceCompiler;

/**
 * Regression suite, part 2: named tests that pin behaviour Java 25 changed, or that is easy to
 * break when upgrading from Java 24. Each name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    @Test
    void ioClassMovedFromJavaIoToJavaLang() {
        // Java 23/24 previews had java.io.IO; the final JEP 512 put IO in java.lang.
        assertEquals("java.lang", IO.class.getPackageName());
        assertThrows(ClassNotFoundException.class, () -> Class.forName("java.io.IO"));
    }

    @Test
    void compactSourceFilesNoLongerStaticallyImportIoMethods(@TempDir Path dir) throws Exception {
        // In the previews, println(...) worked unqualified in a simple source file. In Java 25 it
        // must be IO.println(...): code written against the previews fails to compile.
        Path source = dir.resolve("Old.java");
        Files.writeString(source, "void main() { println(\"hi\"); }\n");
        SourceCompiler.Outcome outcome = SourceCompiler.compile(dir.resolve("out"), List.of(), source);
        assertFalse(outcome.success());
        assertTrue(outcome.diagnostics().contains("cannot find symbol"), outcome.diagnostics());
    }

    @Test
    void compactSourceFilesNeedNoPreviewFlag(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("New.java");
        Files.writeString(source, "void main() { IO.println(List.of(1, 2)); }\n");
        SourceCompiler.Outcome outcome = SourceCompiler.compile(dir.resolve("out"), List.of("--release", "25"), source);
        assertTrue(outcome.success(), outcome.diagnostics());
    }

    @Test
    void ioPrintlnWritesToSystemOut() {
        JavaLauncher.Result result = JavaLauncher.run(Path.of("").toAbsolutePath(), List.of(Path.of("samples", "compact", "Greeting.java").toString()));
        assertEquals("", result.stderr());
        assertTrue(result.stdout().contains("Hello, compact source file!"));
    }

    @Test
    void scopedValueApiHasNoCallWhereOrRunWhere() {
        // Removed in Java 24 (JEP 487); final API uses where(...).run/call.
        for (Method m : ScopedValue.class.getMethods()) {
            assertNotEquals("runWhere", m.getName());
            assertNotEquals("callWhere", m.getName());
        }
    }

    @Test
    void emptyPathFileBehavesLikeTheCurrentDirectorySinceJava25() {
        // JDK-8024695: new File("") used to report exists() == false; in 25 it acts like user.dir.
        File empty = new File("");
        assertTrue(empty.exists());
        assertTrue(empty.isDirectory());
    }

    @Test
    void securityManagerStillCannotBeEnabled() {
        JavaLauncher.Result result = JavaLauncher.run("-Djava.security.manager=allow", "-version");
        assertEquals(1, result.exitCode());
        // The VM prints the initialisation error on stdout or stderr depending on the phase; check both.
        assertTrue(result.allOutput().contains("Enabling a Security Manager is not supported"), result.allOutput());
    }

    @Test
    void nonGenerationalZgcSwitchIsStillIgnoredWithAWarning() {
        // Removed in Java 24 (JEP 490); Java 25 keeps accepting the flag but ignores it.
        JavaLauncher.Result result = JavaLauncher.run("-XX:+UseZGC", "-XX:-ZGenerational", "-version");
        assertEquals(0, result.exitCode());
        assertTrue(result.stderr().contains("Ignoring option ZGenerational"), result.stderr());
    }

    @Test
    void powExactRejectsNegativeExponents() {
        assertThrows(ArithmeticException.class, () -> Math.powExact(2L, -1));
    }

    @Test
    void readAllLinesDropsTheTerminatorOfTheLastLine() throws Exception {
        assertEquals(List.of("a", "b"), java.io.Reader.of("a\nb\n").readAllLines());
    }

    @Test
    void hkdfStaysAvailableUnderItsStandardNames() throws Exception {
        for (String name : List.of("HKDF-SHA256", "HKDF-SHA384", "HKDF-SHA512")) {
            assertEquals(name, javax.crypto.KDF.getInstance(name).getAlgorithm());
        }
    }
}
