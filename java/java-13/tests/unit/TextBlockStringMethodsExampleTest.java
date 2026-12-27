package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java13.textblockapi.TextBlockStringMethodsExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link TextBlockStringMethodsExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TextBlockStringMethodsExampleTest {

    /** Common indentation and trailing spaces are removed; a blank last line counts. */
    @Test
    void stripIndent() {
        assertEquals("a\n  b\n", TextBlockStringMethodsExample.stripIndent("    a   \n      b\n    "));
        assertEquals("x", TextBlockStringMethodsExample.stripIndent("   x"));
        assertEquals("", TextBlockStringMethodsExample.stripIndent(""));
    }

    /** Escapes written as characters become real characters. */
    @Test
    void translateEscapes() {
        assertEquals("a\tb\n\"q\"\\", TextBlockStringMethodsExample.translateEscapes("a\\tb\\n\\\"q\\\"\\\\"));
        assertEquals("A", TextBlockStringMethodsExample.translateEscapes("\\101"));
    }

    /** An unknown escape is rejected. */
    @Test
    void translateEscapesRejectsUnknown() {
        assertThrows(IllegalArgumentException.class, () -> TextBlockStringMethodsExample.translateEscapes("\\q"));
    }

    /** formatted is String.format on the receiver. */
    @Test
    void formatted() {
        // Both use the default locale, so the decimal separator is the machine's in both.
        assertEquals(String.format("%d items, %.2f each", 7, 1.5), TextBlockStringMethodsExample.formatted("%d items, %.2f each", 7, 1.5));
        assertEquals("no args", TextBlockStringMethodsExample.formatted("no args"));
    }
}
