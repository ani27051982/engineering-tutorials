package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java13.textblocks.TextBlocksExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Unit tests for {@link TextBlocksExample} (PREVIEW in Java 13, JEP 355): content, indentation,
 * trailing newline rules, escapes, and what does not compile.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TextBlocksExampleTest {

    /** javac options for snippets that use the Java 13 preview. */
    static final String[] PREVIEW_OPTIONS = {"--enable-preview", "--release", "13"};

    /** The JSON text block equals the hand-escaped string. */
    @Test
    void jsonEqualsOldStyle() {
        assertEquals(TextBlocksExample.jsonOldStyle(), TextBlocksExample.json());
        assertTrue(TextBlocksExample.json().startsWith("{\n  \"name\""), "incidental indentation removed, essential kept");
    }

    /** Closing delimiter on the last content line: no trailing newline. */
    @Test
    void sqlHasNoTrailingNewline() {
        assertEquals("SELECT id, name\nFROM customers\nWHERE country = 'IN'", TextBlocksExample.sql());
    }

    /** Moving the closing delimiter left keeps extra indentation. */
    @Test
    void delimiterControlsIndentation() {
        assertEquals("  first\n  second\n", TextBlocksExample.indentedByDelimiter());
    }

    /** Escapes are processed after stripping; \040 keeps a trailing space. */
    @Test
    void escapes() {
        assertEquals("tab:\there\nquote: \"\"\"\noctal space at end: \n", TextBlocksExample.withEscapes());
    }

    /** The shortest text block is the empty string. */
    @Test
    void emptyBlock() {
        assertTrue(TextBlocksExample.empty().isEmpty());
    }

    /** The opening delimiter must be followed by a line break. */
    @Test
    void contentOnOpeningLineDoesNotCompile() {
        String source = "public class Snippet { String s = \"\"\"hello\"\"\"; }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW_OPTIONS).isEmpty());
    }
}
