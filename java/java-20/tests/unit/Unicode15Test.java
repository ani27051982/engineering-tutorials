package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java20.unicode15.Unicode15;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link Unicode15}: scripts, blocks and regex classes from Unicode 15.0,
 * which the JDK supports since Java 20.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class Unicode15Test {

    @Test
    void kawiIsANewScriptAndBlock() {
        assertEquals(Character.UnicodeScript.KAWI, Unicode15.scriptOf(Unicode15.KAWI_LETTER_A));
        assertEquals(Character.UnicodeBlock.KAWI, Unicode15.blockOf(Unicode15.KAWI_LETTER_A));
        assertTrue(Character.isLetter(Unicode15.KAWI_LETTER_A));
    }

    @Test
    void nagMundariIsANewScript() {
        assertEquals(Character.UnicodeScript.NAG_MUNDARI, Unicode15.scriptOf(Unicode15.NAG_MUNDARI_LETTER_O));
    }

    @Test
    void cjkExtensionHIsHan() {
        assertEquals(Character.UnicodeScript.HAN, Unicode15.scriptOf(Unicode15.CJK_EXT_H_FIRST));
        assertTrue(Character.isIdeographic(Unicode15.CJK_EXT_H_FIRST));
    }

    @Test
    void regexScriptClassKnowsKawi() {
        assertTrue(Unicode15.isAllKawi(new String(Character.toChars(Unicode15.KAWI_LETTER_A))));
        assertFalse(Unicode15.isAllKawi("abc"));
        // Edge case: "+" needs at least one character.
        assertFalse(Unicode15.isAllKawi(""));
    }

    @Test
    void codePointNamesAreUpperCaseHex() {
        assertEquals("U+11F04", Unicode15.name(Unicode15.KAWI_LETTER_A));
    }
}
