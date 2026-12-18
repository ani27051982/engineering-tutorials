package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java16.patternmatching.PatternMatchingExample;
import com.tutorials.java16.patternmatching.PatternMatchingExample.Money;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PatternMatchingExample}: type patterns with guards, reassignable binding
 * variables, flow scoping and recursive matching on generic containers.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PatternMatchingExampleTest {

    @Test
    void toIntHandlesEachType() {
        assertEquals(5, PatternMatchingExample.toInt(5));
        assertEquals(-3, PatternMatchingExample.toInt(" -3"));
        assertEquals(0, PatternMatchingExample.toInt(false));
    }

    @Test
    void toIntRejectsBlankNullAndOthers() {
        assertThrows(IllegalArgumentException.class, () -> PatternMatchingExample.toInt("   "));
        assertThrows(IllegalArgumentException.class, () -> PatternMatchingExample.toInt(null));
        assertThrows(NumberFormatException.class, () -> PatternMatchingExample.toInt("abc"));
    }

    @Test
    void bindingCanBeReassigned() {
        assertEquals("X", PatternMatchingExample.normalise(" x "));
        assertEquals("null", PatternMatchingExample.normalise(null));
    }

    @Test
    void flowScopingWithContinue() {
        assertEquals(List.of(1, 2), PatternMatchingExample.lengths(Arrays.asList("a", null, "", "bb", 7)));
    }

    @Test
    void countLeavesRecursively() {
        assertEquals(0, PatternMatchingExample.countLeaves(Map.of()));
        assertEquals(3, PatternMatchingExample.countLeaves(List.of(1, List.of(2, Map.of("k", 3)))));
        assertEquals(0, PatternMatchingExample.countLeaves(null));
    }

    @Test
    void equalsWithPattern() {
        Money m = new Money(1, "EUR");
        assertTrue(m.equals(m));
        assertTrue(m.equals(new Money(1, "EUR")));
        assertFalse(m.equals(new Money(1, "USD")));
        assertFalse(m.equals("1 EUR"));
    }

    /** Equal amounts hash alike, as the equals/hashCode contract requires. */
    @Test
    void equalMoneyHasEqualHashCodes() {
        assertEquals(new Money(250, "EUR").hashCode(), new Money(250, "EUR").hashCode());
        assertEquals(Long.hashCode(250) * 31 + "EUR".hashCode(), new Money(250, "EUR").hashCode());
    }
}
