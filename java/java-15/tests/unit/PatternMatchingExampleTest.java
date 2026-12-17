package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.tutorials.java15.patternmatching.PatternMatchingExample;
import com.tutorials.java15.patternmatching.PatternMatchingExample.Temperature;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PatternMatchingExample} (PREVIEW in Java 15): type patterns, guards with
 * {@code &&}, flow scoping after a negated test, and null handling.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PatternMatchingExampleTest {

    @Test
    void guardsAreCheckedInOrder() {
        assertEquals("large integer 101", PatternMatchingExample.describe(101));
        assertEquals("integer 100", PatternMatchingExample.describe(100));
    }

    @Test
    void stringsListsAndOthers() {
        assertEquals("string of length 3", PatternMatchingExample.describe("abc"));
        assertEquals("something else: ", PatternMatchingExample.describe(""));
        assertEquals("list with 0 element(s)", PatternMatchingExample.describe(List.of()));
        assertEquals("something else: 1.5", PatternMatchingExample.describe(1.5));
    }

    /** null never matches a type pattern, so no NullPointerException. */
    @Test
    void nullNeverMatches() {
        assertEquals("something else: null", PatternMatchingExample.describe(null));
        assertEquals("?", PatternMatchingExample.initial(null));
    }

    @Test
    void negatedTestScopesBindingAfterReturn() {
        assertEquals("P", PatternMatchingExample.initial("pattern"));
        assertEquals("?", PatternMatchingExample.initial(""));
        assertEquals("?", PatternMatchingExample.initial(new StringBuilder("sb")));
    }

    @Test
    void equalsWithPattern() {
        assertEquals(new Temperature(5, "C"), new Temperature(5, "C"));
        assertNotEquals(new Temperature(5, "C"), new Temperature(5, "F"));
        assertFalse(new Temperature(5, "C").equals(null));
    }

    @Test
    void totalAddsNumbersAndNumericStrings() {
        assertEquals(10, PatternMatchingExample.total(List.of(1, "2", 3L, 4.9, "x")));
        assertEquals(0, PatternMatchingExample.total(Arrays.asList("", null, "-1")));
    }
}
