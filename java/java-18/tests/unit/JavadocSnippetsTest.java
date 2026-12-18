package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java18.javadocsnippets.JavadocSnippets;
import com.tutorials.java18.javadocsnippets.JavadocSnippets.PageFacts;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link JavadocSnippets} (JEP 413): the javadoc tool renders inline and external
 * snippets, keeps only the selected region and strips markup comments.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JavadocSnippetsTest {

    @Test
    void demoSourcesAreDocumentedWithSnippets() {
        PageFacts facts = JavadocSnippets.documentDemo();
        assertTrue(facts.generated());
        assertTrue(facts.inlineSnippetShown());
        assertTrue(facts.regionShown());
        assertTrue(facts.codeOutsideRegionHidden());
        assertTrue(facts.markupCommentsRemoved());
        assertTrue(facts.highlightRendered());
    }

    @Test
    void writtenSourcesProduceZeroExitCode(@TempDir Path dir) {
        JavadocSnippets.writeDemoSources(dir.resolve("src"));
        assertEquals(0, JavadocSnippets.runJavadoc(dir.resolve("src"), dir.resolve("out"), "demo"));
    }

    @Test
    void inspectingAnEmptyFolderReportsNothingGenerated(@TempDir Path dir) {
        PageFacts facts = JavadocSnippets.inspect(dir);
        assertFalse(facts.generated());
        assertFalse(facts.inlineSnippetShown());
    }

    @Test
    void unknownPackageMakesJavadocFail(@TempDir Path dir) {
        assertNotEquals(0, JavadocSnippets.runJavadoc(dir, dir.resolve("out"), "no.such.pkg"));
    }

    /** Sources cannot be written under a path that is a file, not a folder. */
    @Test
    void writingSourcesUnderAFileFails(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("not-a-folder"), "x");
        assertThrows(UncheckedIOException.class, () -> JavadocSnippets.writeDemoSources(file));
    }

    /** A page path that exists but cannot be read as a file is reported, not treated as "not generated". */
    @Test
    void unreadablePageIsReported(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("demo").resolve("Greeter.html"));
        assertThrows(UncheckedIOException.class, () -> JavadocSnippets.inspect(dir));
    }
}
