package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java14.patternmatching.InstanceofPatternExample;
import com.tutorials.java14.patternmatching.InstanceofPatternExample.Money;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Unit tests for pattern matching for instanceof (PREVIEW, JEP 305), including the scoping rules
 * checked by compiling snippets.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InstanceofPatternExampleTest {

    /** javac options for snippets that use this release's preview features. */
    static final String[] PREVIEW = {"--enable-preview", "--release", "14"};

    /** Each branch binds a variable of its own type. */
    @Test
    void describe() {
        assertEquals("int 6 (value + 1)", InstanceofPatternExample.describe(5));
        assertEquals("text of length 3", InstanceofPatternExample.describe("abc"));
        assertEquals("int[] with 0 elements", InstanceofPatternExample.describe(new int[0]));
        assertEquals("list of 1", InstanceofPatternExample.describe(List.of(1)));
        assertEquals("something else: 1.5", InstanceofPatternExample.describe(1.5));
    }

    /** null never matches a pattern. */
    @Test
    void nullNeverMatches() {
        assertEquals("something else: null", InstanceofPatternExample.describe(null));
        assertFalse(InstanceofPatternExample.isNonBlankText(null));
        assertEquals(-1, InstanceofPatternExample.doubled(null));
    }

    /** && sees the binding. */
    @Test
    void andOperator() {
        assertTrue(InstanceofPatternExample.isNonBlankText("x"));
        assertFalse(InstanceofPatternExample.isNonBlankText(" \t"));
        assertFalse(InstanceofPatternExample.isNonBlankText(42));
    }

    /** Negated test with early return. */
    @Test
    void earlyReturn() {
        assertEquals(42, InstanceofPatternExample.doubled(21));
        assertEquals(-1, InstanceofPatternExample.doubled(21L), "a Long is not an Integer");
    }

    /** equals written with a pattern. */
    @Test
    void equalsWithPattern() {
        assertEquals(new Money(5, "EUR"), new Money(5, "EUR"));
        assertNotEquals(new Money(5, "EUR"), new Money(5, "USD"));
        assertFalse(new Money(5, "EUR").equals(null));
    }

    /** Only numbers are summed. */
    @Test
    void sumOfNumbers() {
        assertEquals(6, InstanceofPatternExample.sumOfNumbers(Arrays.asList(1, null, "2", 2L, 3.7)));
    }

    /** The binding is NOT in scope on the right of ||. */
    @Test
    void bindingNotInScopeAfterOr() {
        String source = "public class Snippet { boolean f(Object o) { return o instanceof String s || s.isEmpty(); } }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW).isEmpty());
    }

    /** The plain pattern compiles with the preview flag. */
    @Test
    void patternCompilesWithPreviewFlag() {
        String source = "public class Snippet { int f(Object o) { return o instanceof String s ? s.length() : 0; } }";
        assertTrue(InMemoryCompiler.errors("Snippet", source, PREVIEW).isEmpty());
    }

    /** Equal amounts hash alike, as the equals/hashCode contract requires. */
    @Test
    void equalMoneyHasEqualHashCodes() {
        assertEquals(new Money(5, "EUR").hashCode(), new Money(5, "EUR").hashCode());
        assertEquals(Long.hashCode(5) * 31 + "EUR".hashCode(), new Money(5, "EUR").hashCode());
    }
}
