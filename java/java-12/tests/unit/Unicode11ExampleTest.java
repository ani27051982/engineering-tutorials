package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java12.unicode.Unicode11Example;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link Unicode11Example}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class Unicode11ExampleTest {

    /** New emoji are defined with their official names. */
    @Test
    void emoji() {
        assertEquals("SMILING FACE WITH SMILING EYES AND THREE HEARTS", Character.getName(Unicode11Example.SMILING_FACE_WITH_HEARTS));
        assertEquals("EMOJI COMPONENT RED HAIR", Character.getName(Unicode11Example.RED_HAIR));
    }

    /** Georgian Mtavruli capitals are upper-case letters. */
    @Test
    void mtavruli() {
        assertTrue(Character.isUpperCase(Unicode11Example.GEORGIAN_MTAVRULI_AN));
        assertTrue(Unicode11Example.describe(Unicode11Example.GEORGIAN_MTAVRULI_AN).startsWith("U+1C90 defined=true"));
    }
}
