package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java14.textblocks.TextBlocksSecondPreviewExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Unit tests for the second text block preview (JEP 368): the two new escapes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TextBlocksSecondPreviewExampleTest {

    /** javac options for snippets that use this release's preview features. */
    static final String[] PREVIEW = {"--enable-preview", "--release", "14"};

    /** A backslash at the end of a line joins the lines. */
    @Test
    void lineContinuation() {
        assertEquals("Text blocks in Java 14 can wrap a long line without adding a newline to the value.",
                TextBlocksSecondPreviewExample.longLine());
    }

    /** \s keeps the padding: every line is 8 characters. */
    @Test
    void spaceEscapeKeepsPadding() {
        assertEquals("red     \ngreen   \nblue    \n", TextBlocksSecondPreviewExample.fixedWidth());
    }

    /** The template still works as in Java 13. */
    @Test
    void jsonTemplate() {
        assertEquals("{\"name\": \"x\"}\n", TextBlocksSecondPreviewExample.json("x"));
    }

    /** \s is also accepted in an ordinary string literal (with this release's preview flag). */
    @Test
    void spaceEscapeCompilesInOrdinaryLiteral() {
        String source = "public class Snippet { static String s = \"a\\sb\"; }";
        assertTrue(InMemoryCompiler.errors("Snippet", source, PREVIEW).isEmpty());
    }

    /** Text blocks still need the preview flag in Java 14. */
    @Test
    void textBlocksNeedThePreviewFlag() {
        String source = "public class Snippet { static String s = \"\"\"\n    a\n    \"\"\"; }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, "--release", "14").isEmpty());
    }
}
