package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java23.markdowndoc.MarkdownDocExample;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration test for JEP 467 (Markdown documentation comments, standard in Java 23): runs the
 * real {@code javadoc} tool of the running JDK on {@code samples/markdowndoc} and checks that the
 * Markdown became HTML. A second test runs {@code javac} with the new
 * {@code -Xlint:dangling-doc-comments} option, which Java 23 added alongside Markdown comments.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class MarkdownJavadocIntegrationTest {

    /** Generated once for all tests: javadoc takes a second or two. */
    @TempDir
    static Path docs;

    /** The page generated for the sample record. */
    private static String circleHtml;

    /**
     * Runs javadoc once and keeps the Circle page.
     *
     * @throws IOException if the page cannot be read
     */
    @BeforeAll
    static void runJavadoc() throws IOException {
        MarkdownDocExample.JavadocRun run = MarkdownDocExample.runJavadoc(MarkdownDocExample.SAMPLES, docs);
        assertEquals(0, run.exitCode(), run.output());
        circleHtml = Files.readString(docs.resolve("com/example/geometry/Circle.html"), StandardCharsets.UTF_8);
    }

    /** Emphasis and inline code: **bold** becomes strong, `code` becomes a code element. */
    @Test
    void inlineMarkdownBecomesHtml() {
        assertTrue(circleHtml.contains("<strong>entirely in Markdown</strong>"));
        assertTrue(circleHtml.contains("<code>radius()</code>"));
    }

    /** Block constructs: lists, GitHub-style tables and fenced code blocks are rendered. */
    @Test
    void listsTablesAndCodeBlocksAreRendered() {
        assertTrue(circleHtml.contains("<li>a bulleted list</li>"));
        assertTrue(circleHtml.contains("<table"));
        assertTrue(circleHtml.contains("<pre><code>Circle c = new Circle(2.0);"));
    }

    /** A reference link [Math#PI] becomes a real link into the JDK docs, like {@link}. */
    @Test
    void referenceLinksBecomeLinks() {
        assertTrue(circleHtml.contains("Math.html#PI"));
    }

    /** Block tags keep working, and no raw comment syntax leaks into the page. */
    @Test
    void blockTagsWorkAndNoSlashesLeak() {
        assertTrue(circleHtml.contains("Animesh Kumar Dubey"));     // @author, rendered thanks to -author
        assertFalse(circleHtml.contains("///"));
    }

    /**
     * A doc comment that javac cannot attach to a declaration (here: written after an annotation
     * instead of before it) is reported by {@code -Xlint:dangling-doc-comments}, new in Java 23.
     * Such a comment is silently missing from the generated documentation, which is why the lint
     * exists.
     */
    @Test
    void danglingDocCommentIsReported() {
        String source = """
                /// Documented class.
                public class Dangling {

                    @Deprecated
                    /// Placed after the annotation: javac cannot attach it to the method.
                    void old() {
                    }
                }
                """;
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///Dangling.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        // -proc:none keeps javac from looking for annotation processors; -d into the temp folder.
        boolean ok = javac.getTask(null, null, diagnostics,
                List.of("-Xlint:dangling-doc-comments", "-proc:none", "-d", docs.resolve("classes").toString()),
                null, List.of(file)).call();
        assertTrue(ok, "a lint warning must not fail the compilation");
        List<Diagnostic<? extends JavaFileObject>> warnings = diagnostics.getDiagnostics().stream()
                .filter(d -> d.getKind() == Diagnostic.Kind.WARNING)
                .toList();
        assertEquals(1, warnings.size(), warnings.toString());
        assertEquals(5, warnings.get(0).getLineNumber()); // the line of the misplaced comment
        // The diagnostic key is stable across locales; the English text reads "documentation
        // comment is not attached to any declaration".
        assertTrue(warnings.get(0).getCode().contains("dangling.doc.comment"), warnings.get(0).getCode());
        assertTrue(warnings.get(0).getMessage(Locale.ROOT).contains("not attached"));
    }
}
