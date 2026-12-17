package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.stringapi.StringApiExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StringApiExample}: every new String method with normal and edge inputs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StringApiExampleTest {

    private static final String EM = StringApiExample.EM_SPACE;

    /** isBlank: empty, whitespace-only (including Unicode spaces) and non-blank. */
    @Test
    void isBlank() {
        assertTrue(StringApiExample.isBlank(""));
        assertTrue(StringApiExample.isBlank(" \t\r\n"));
        assertTrue(StringApiExample.isBlank(EM + "\u3000"), "Unicode spaces count as blank");
        assertFalse(StringApiExample.isBlank(" x "));
    }

    /** lines: all three line terminators, empty lines in the middle kept. */
    @Test
    void linesSplitsOnAllTerminators() {
        assertEquals(List.of("a", "b", "", "c"), StringApiExample.lines("a\rb\r\n\nc"));
        assertEquals(List.of(), StringApiExample.lines(""));
    }

    /** strip handles Unicode whitespace that trim keeps. */
    @Test
    void stripVersusTrim() {
        String text = EM + "x" + EM;
        assertEquals("x", StringApiExample.strip(text));
        assertEquals(text, StringApiExample.trim(text));
        assertEquals("x" + EM, StringApiExample.stripLeading(text));
        assertEquals(EM + "x", StringApiExample.stripTrailing(text));
    }

    /** trim removes control characters below space; strip does not (they are not whitespace). */
    @Test
    void trimRemovesControlCharactersStripKeepsThem() {
        String bell = "\u0007x";
        assertEquals("x", StringApiExample.trim(bell));
        assertEquals(bell, StringApiExample.strip(bell));
    }

    /** repeat: normal, zero and the error path. */
    @Test
    void repeat() {
        assertEquals("---", StringApiExample.repeat("-", 3));
        assertEquals("", StringApiExample.repeat("abc", 0));
        assertEquals("", StringApiExample.repeat("", 5));
        assertThrows(IllegalArgumentException.class, () -> StringApiExample.repeat("a", -1));
    }

    /** box draws a border as wide as the title. */
    @Test
    void box() {
        assertEquals("+----+\n| ab |\n+----+", StringApiExample.box("ab"));
    }

    /** Character.toString(int) builds surrogate pairs and rejects invalid code points. */
    @Test
    void fromCodePoint() {
        assertEquals("A", StringApiExample.fromCodePoint(65));
        assertEquals("\uD83D\uDE00", StringApiExample.fromCodePoint(0x1F600));
        assertThrows(IllegalArgumentException.class, () -> StringApiExample.fromCodePoint(0x110000));
    }
}
