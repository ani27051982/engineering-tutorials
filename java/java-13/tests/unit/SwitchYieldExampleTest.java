package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java13.switchexpressions.SwitchYieldExample;
import com.tutorials.java13.switchexpressions.SwitchYieldExample.Size;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Unit tests for {@link SwitchYieldExample} (PREVIEW in Java 13, JEP 354).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SwitchYieldExampleTest {

    /** javac options for snippets that use the Java 13 preview. */
    static final String[] PREVIEW_OPTIONS = {"--enable-preview", "--release", "13"};

    /** Arrow arms and the yielding block. */
    @Test
    void prices() {
        assertEquals(1500, SwitchYieldExample.priceInCents(Size.S, false));
        assertEquals(1500, SwitchYieldExample.priceInCents(Size.M, true));
        assertEquals(1700, SwitchYieldExample.priceInCents(Size.L, true));
        assertEquals(1900, SwitchYieldExample.priceInCents(Size.XL, false));
        assertEquals(1700, SwitchYieldExample.priceInCents(Size.XL, true));
    }

    /** Colon groups with yield, including fall-through and the default branch. */
    @Test
    void statusTexts() {
        assertEquals("OK", SwitchYieldExample.httpStatusText(200));
        assertEquals("Redirect", SwitchYieldExample.httpStatusText(301));
        assertEquals("Redirect", SwitchYieldExample.httpStatusText(302));
        assertEquals("Not Found", SwitchYieldExample.httpStatusText(404));
        assertEquals("Server Error", SwitchYieldExample.httpStatusText(500));
        assertEquals("Other", SwitchYieldExample.httpStatusText(100));
    }

    /** A switch expression used as an argument. */
    @Test
    void describe() {
        assertEquals("size XL is large", SwitchYieldExample.describe(Size.XL));
        assertThrows(NullPointerException.class, () -> SwitchYieldExample.describe(null));
    }

    /** A local variable may still be called yield. */
    @Test
    void yieldIsNotAKeyword() {
        assertEquals(6, SwitchYieldExample.countYield());
    }

    /** Java 12's break-with-value no longer compiles. */
    @Test
    void breakWithValueNoLongerCompiles() {
        String source = "public class Snippet { static int f(int x) { return switch (x) { case 1: break 10; default: break 0; }; } }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW_OPTIONS).isEmpty());
    }

    /** The same snippet with yield compiles. */
    @Test
    void yieldCompiles() {
        String source = "public class Snippet { static int f(int x) { return switch (x) { case 1: yield 10; default: yield 0; }; } }";
        assertTrue(InMemoryCompiler.errors("Snippet", source, PREVIEW_OPTIONS).isEmpty());
    }
}
