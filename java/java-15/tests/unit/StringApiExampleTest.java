package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.stringapi.StringApiExample;
import java.nio.CharBuffer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StringApiExample}: formatted, stripIndent, translateEscapes and
 * CharSequence.isEmpty, including the edge cases that surprise people.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StringApiExampleTest {

    @Test
    void formattedPadsLikeStringFormat() {
        assertEquals("book     x  3", StringApiExample.orderLine("book", 3));
        assertEquals(String.format("%-8s x%3d", "pen", 7), StringApiExample.orderLine("pen", 7));
    }

    @Test
    void stripIndentRemovesCommonIndentation() {
        assertEquals("a\n  b", StringApiExample.unindent("  a\n    b"));
    }

    /** A final line break creates an empty last line with indentation 0, so nothing is removed. */
    @Test
    void stripIndentWithTrailingNewlineKeepsIndentation() {
        assertEquals("  a\n    b\n", StringApiExample.unindent("  a\n    b\n"));
    }

    @Test
    void stripIndentRemovesTrailingSpacesAndNormalisesLineEndings() {
        assertEquals("a\nb", StringApiExample.unindent("a   \r\nb"));
    }

    @Test
    void translateEscapesHandlesCommonAndOctalEscapes() {
        assertEquals("a\tb\nc", StringApiExample.unescape("a\\tb\\nc"));
        assertEquals("AB", StringApiExample.unescape("\\101\\102"));
        assertEquals("x y", StringApiExample.unescape("x\\sy"));
    }

    @Test
    void translateEscapesRejectsUnknownEscape() {
        assertThrows(IllegalArgumentException.class, () -> StringApiExample.unescape("\\q"));
    }

    /** Unicode escapes are a compiler feature, not an escape sequence, so they are rejected. */
    @Test
    void translateEscapesDoesNotHandleUnicodeEscapes() {
        assertThrows(IllegalArgumentException.class, () -> StringApiExample.unescape("\\u0041"));
    }

    @Test
    void isEmptyWorksForEveryCharSequence() {
        assertTrue(StringApiExample.isBlankInput(""));
        assertTrue(StringApiExample.isBlankInput(new StringBuilder()));
        assertFalse(StringApiExample.isBlankInput(new StringBuilder("x")));
        assertFalse(StringApiExample.isBlankInput(CharBuffer.wrap("abc")));
    }

    /** isEmpty is about length, not about whitespace: a blank string is not empty. */
    @Test
    void isEmptyIsNotIsBlank() {
        assertFalse(StringApiExample.isBlankInput("   "));
    }
}
