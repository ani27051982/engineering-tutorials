package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration test for the Java 20 javac lint {@code -Xlint:lossy-conversions}: compiles
 * {@code samples/lossy-conversions} with the JDK's own compiler (javax.tools) and checks that
 * exactly the two compound assignments marked LOSSY in the sample are reported, and that the
 * same source compiles silently without the flag.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class LossyConversionsLintIntegrationTest {

    private static final Path SAMPLE = Path.of("samples", "lossy-conversions", "src", "shop", "Totals.java");

    /** Compiles the sample with the given options and returns the warnings, "line:message". */
    private static List<String> compile(Path out, String... options) throws Exception {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager files = javac.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            List<String> args = new ArrayList<>(List.of(options));
            args.addAll(List.of("-d", out.toString()));
            boolean ok = javac.getTask(null, files, diagnostics, args, null,
                    files.getJavaFileObjects(SAMPLE.toFile())).call();
            assertTrue(ok, "the sample must compile; warnings are not errors");
        }
        List<String> warnings = new ArrayList<>();
        for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
            if (d.getKind() == Diagnostic.Kind.WARNING || d.getKind() == Diagnostic.Kind.MANDATORY_WARNING) {
                warnings.add(d.getLineNumber() + ":" + d.getMessage(Locale.ROOT));
            }
        }
        return warnings;
    }

    /** Line numbers of the sample's lines that contain a marker comment. */
    private static List<Long> linesMarked(String marker) throws Exception {
        List<String> lines = Files.readAllLines(SAMPLE);
        List<Long> numbers = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(marker)) {
                numbers.add((long) i + 1);
            }
        }
        return numbers;
    }

    @Test
    void lintReportsExactlyTheMarkedCompoundAssignments(@TempDir Path out) throws Exception {
        List<String> warnings = compile(out, "-Xlint:lossy-conversions");
        assertEquals(2, warnings.size(), warnings.toString());
        List<Long> marked = linesMarked("LOSSY");
        assertEquals(marked.get(0) + ":implicit cast from double to int in compound assignment is possibly lossy",
                warnings.get(0));
        assertEquals(marked.get(1) + ":implicit cast from int to byte in compound assignment is possibly lossy",
                warnings.get(1));
        assertTrue(Files.exists(out.resolve("shop").resolve("Totals.class")));
    }

    @Test
    void withoutTheFlagTheSameCodeCompilesSilently(@TempDir Path out) throws Exception {
        // The lint is off by default: that is why these bugs went unnoticed for decades.
        assertEquals(List.of(), compile(out));
    }

    @Test
    void lintAllIncludesLossyConversions(@TempDir Path out) throws Exception {
        assertEquals(2, compile(out, "-Xlint:all").size());
    }
}
