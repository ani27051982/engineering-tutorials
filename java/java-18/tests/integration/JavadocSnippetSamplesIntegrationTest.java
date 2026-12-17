package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java18.javadocsnippets.JavadocSnippets;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration: JEP 413 on a real sample tree. The javadoc tool documents
 * {@code samples/javadoc-snippets}, and the external snippet file is compiled and run with the
 * compiler API, showing that snippet code can be tested like any other code.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JavadocSnippetSamplesIntegrationTest {

    private static final Path SAMPLE = Paths.get("samples", "javadoc-snippets", "src");

    @Test
    void javadocRendersInlineAndExternalSnippets(@TempDir Path out) throws Exception {
        assertEquals(0, JavadocSnippets.runJavadoc(SAMPLE, out, "com.example.shop"));
        String html = Files.readString(out.resolve("com/example/shop/PriceCalculator.html"));
        // Inline snippet, with @highlight rendered and its markup comment gone.
        assertTrue(html.contains("<span class=\"bold\">totalCents</span>") || html.contains("<b>totalCents</b>"), "highlight");
        assertTrue(html.contains("10 % off"), "plain comment kept");
        assertFalse(html.contains("// @highlight"), "markup removed");
        // External snippet: only the region, with @replace applied and @link turned into a link.
        assertTrue(html.contains("calculator.totalCents(3, 400);"), "replace applied");
        assertFalse(html.contains("quantityHiddenFromDocs"), "code outside region and replaced text gone");
        assertTrue(html.contains("href=\"PriceCalculator.html\""), "link generated");
    }

    @Test
    void externalSnippetFileCompilesAndRuns(@TempDir Path classes) throws Exception {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        int status = javac.run(null, log, log, "-d", classes.toString(),
                SAMPLE.resolve("com/example/shop/PriceCalculator.java").toString(),
                SAMPLE.resolve("com/example/shop/snippet-files/CheckoutExample.java").toString());
        assertEquals(0, status, log.toString(StandardCharsets.UTF_8));

        // Run CheckoutExample.main in-process, capturing System.out for the duration of the call.
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()})) {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            loader.loadClass("CheckoutExample").getMethod("main", String[].class).invoke(null, (Object) new String[0]);
        } finally {
            System.setOut(original);
        }
        // 3 x 400 cents with 25 % off.
        assertEquals("total = 900", captured.toString(StandardCharsets.UTF_8).trim());
    }
}
