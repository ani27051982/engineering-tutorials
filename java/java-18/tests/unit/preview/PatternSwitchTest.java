package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java18.preview.patternswitch.PatternSwitch;
import com.tutorials.java18.preview.patternswitch.PatternSwitch.Circle;
import com.tutorials.java18.preview.patternswitch.PatternSwitch.Rectangle;
import com.tutorials.java18.preview.patternswitch.PatternSwitch.Square;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PatternSwitch} (JEP 420, PREVIEW in Java 18): type patterns, guarded
 * patterns, case null, exhaustive sealed switches and constant labels.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PatternSwitchTest {

    @Test
    void areaCoversEverySealedSubtype() {
        assertEquals(Math.PI, PatternSwitch.area(new Circle(1)), 1e-9);
        assertEquals(9.0, PatternSwitch.area(new Square(3)), 1e-9);
        assertEquals(6.0, PatternSwitch.area(new Rectangle(2, 3)), 1e-9);
    }

    @Test
    void caseNullHandlesNull() {
        assertTrue(PatternSwitch.describe(null).startsWith("null"));
    }

    @Test
    void guardedPatternIsTriedBeforeTheUnguardedOne() {
        assertEquals("an empty string", PatternSwitch.describe(""));
        assertEquals("a string of length 3", PatternSwitch.describe("abc"));
    }

    @Test
    void guardOnIntegerSplitsTheRange() {
        assertEquals("an integer 100", PatternSwitch.describe(100));
        assertEquals("a big integer 101", PatternSwitch.describe(101));
    }

    @Test
    void sealedInterfaceAndGenericTypePatternsMatch() {
        assertEquals("a shape with area 4.00", PatternSwitch.describe(new Square(2)));
        assertEquals("a list of 0 element(s)", PatternSwitch.describe(List.of()));
    }

    @Test
    void defaultCatchesEverythingElse() {
        assertEquals("something else: Character", PatternSwitch.describe('c'));
    }

    @Test
    void constantLabelComesBeforeGuardedPattern() {
        assertEquals("zero", PatternSwitch.sign(0));
        assertEquals("positive", PatternSwitch.sign(1));
        assertEquals("negative", PatternSwitch.sign(Integer.MIN_VALUE));
    }

    @Test
    void switchWithoutCaseNullStillThrowsNullPointerException() {
        assertThrows(NullPointerException.class, () -> PatternSwitch.withoutCaseNull(null));
    }

    @Test
    void parenthesizedGuardedPatternInInstanceof() {
        assertTrue(PatternSwitch.isShortWord("java"));
        assertFalse(PatternSwitch.isShortWord("    "));
        assertFalse(PatternSwitch.isShortWord("longer"));
        assertFalse(PatternSwitch.isShortWord(42));
    }

    @Test
    void statementSwitchWithPatterns() {
        assertEquals("round", PatternSwitch.kind(new Circle(2)));
        assertEquals("angular", PatternSwitch.kind(new Rectangle(1, 1)));
    }

    /** Non-null values go through the type pattern or the default branch. */
    @Test
    void switchWithoutCaseNullHandlesNonNullValues() {
        assertEquals("string hi", PatternSwitch.withoutCaseNull("hi"));
        assertEquals("other", PatternSwitch.withoutCaseNull(42));
    }
}
