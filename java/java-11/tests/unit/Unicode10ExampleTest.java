package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.unicode.Unicode10Example;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link Unicode10Example}: characters new in Unicode 10 are known to the JDK.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class Unicode10ExampleTest {

    /** U+20BF is a defined currency symbol with its official name. */
    @Test
    void bitcoinSign() {
        assertTrue(Character.isDefined(Unicode10Example.BITCOIN_SIGN));
        assertEquals("BITCOIN SIGN", Character.getName(Unicode10Example.BITCOIN_SIGN));
        assertTrue(Unicode10Example.isCurrencySymbol(Unicode10Example.BITCOIN_SIGN));
    }

    /** U+1F9D0 is a supplementary character (two chars in UTF-16). */
    @Test
    void faceWithMonocle() {
        assertEquals("FACE WITH MONOCLE", Character.getName(Unicode10Example.FACE_WITH_MONOCLE));
        assertEquals(2, Character.charCount(Unicode10Example.FACE_WITH_MONOCLE));
    }

    /** Edge: letters are not currency symbols; unassigned code points are undefined. */
    @Test
    void negatives() {
        assertFalse(Unicode10Example.isCurrencySymbol('A'));
        assertTrue(Unicode10Example.describe(0x0378).contains("defined=false name=null"));
    }
}
