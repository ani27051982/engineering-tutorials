package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.textblocks.TextBlocksExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link TextBlocksExample}: each test pins one rule of text blocks by comparing
 * the block with the equivalent classic string literal.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TextBlocksExampleTest {

    /** Incidental indentation goes, relative indentation stays, and the block ends with \n. */
    @Test
    void jsonKeepsRelativeIndentationOnly() {
        assertEquals("{\n  \"id\": 42,\n  \"item\": \"book\"\n}\n", TextBlocksExample.jsonOrder());
    }

    /** Closing delimiter on the last content line: no trailing newline. */
    @Test
    void closingDelimiterOnLastLineMeansNoTrailingNewline() {
        assertEquals("one\ntwo", TextBlocksExample.noTrailingNewline());
    }

    /** Moving the closing delimiter left keeps leading spaces. */
    @Test
    void closingDelimiterControlsIndentation() {
        assertEquals("    indented\n", TextBlocksExample.indentedByClosingDelimiter());
    }

    /** The backslash at a line end joins lines. */
    @Test
    void backslashJoinsLines() {
        String text = TextBlocksExample.lineContinuation();
        assertFalse(text.contains("\n"));
        assertEquals("Text blocks keep long lines readable without adding a line break.", text);
    }

    /** {@code \s} produces a space that survives trailing-space stripping. */
    @Test
    void spaceEscapeSurvivesStripping() {
        assertEquals("red  \ngreen \n", TextBlocksExample.trailingSpacesKept());
    }

    /** Only a triple quote needs escaping. */
    @Test
    void tripleQuoteMustBeEscaped() {
        assertEquals("She said \"hi\" and typed \"\"\" in her code.", TextBlocksExample.quotes());
    }

    /** formatted() fills the text block template. */
    @Test
    void formattedFillsTemplate() {
        assertEquals("SELECT id, name\nFROM users\nWHERE active = true\nLIMIT 5",
                TextBlocksExample.sqlQuery("users", 5));
    }

    /** Classic escapes are still processed. */
    @Test
    void escapesAreTranslated() {
        assertEquals("a\tb\nc", TextBlocksExample.escapes());
    }

    /** A text block is an ordinary, interned String constant. */
    @Test
    void textBlockIsAnInternedConstant() {
        assertTrue(TextBlocksExample.sameConstantAsClassicLiteral());
    }

    /** The visualizer used by the demo marks lines and the trailing newline. */
    @Test
    void visualizeShowsLinesAndTrailingNewline() {
        assertEquals("  [a]\n  [<TAB>b]\n  ends with newline: true\n", TextBlocksExample.visualize("a\n\tb\n"));
        assertEquals("  []\n  ends with newline: false\n", TextBlocksExample.visualize(""));
    }
}
