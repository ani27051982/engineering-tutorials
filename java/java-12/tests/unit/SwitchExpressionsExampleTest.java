package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java12.switchexpressions.SwitchExpressionsExample;
import com.tutorials.java12.switchexpressions.SwitchExpressionsExample.Day;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Unit tests for {@link SwitchExpressionsExample} (PREVIEW in Java 12, JEP 325): arrow labels,
 * several labels per case, break-with-value, exhaustiveness and the error paths.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SwitchExpressionsExampleTest {

    /** javac options for snippets that use the Java 12 preview. */
    static final String[] PREVIEW_OPTIONS = {"--enable-preview", "--release", "12"};

    /** Every enum constant is handled by letters(). */
    @Test
    void lettersForEveryDay() {
        assertEquals(6, SwitchExpressionsExample.letters(Day.MONDAY));
        assertEquals(7, SwitchExpressionsExample.letters(Day.TUESDAY));
        assertEquals(9, SwitchExpressionsExample.letters(Day.WEDNESDAY));
        assertEquals(8, SwitchExpressionsExample.letters(Day.SATURDAY));
        for (Day day : Day.values()) {
            assertEquals(day.name().length(), SwitchExpressionsExample.letters(day), day.name());
        }
    }

    /** The block with break-with-value. */
    @Test
    void classify() {
        assertEquals("zero", SwitchExpressionsExample.classify(0));
        assertEquals("small", SwitchExpressionsExample.classify(3));
        assertEquals("large (4)", SwitchExpressionsExample.classify(4));
        assertEquals("negative (-1)", SwitchExpressionsExample.classify(-1));
    }

    /** Old-style labels with fall-through from "start" into "run". */
    @Test
    void commandCode() {
        assertEquals(1, SwitchExpressionsExample.commandCode("start"));
        assertEquals(1, SwitchExpressionsExample.commandCode("run"));
        assertEquals(2, SwitchExpressionsExample.commandCode("stop"));
        assertEquals(-1, SwitchExpressionsExample.commandCode(""));
    }

    /** A null selector still throws NullPointerException, as in a classic switch. */
    @Test
    void nullSelectorThrows() {
        assertThrows(NullPointerException.class, () -> SwitchExpressionsExample.commandCode(null));
        assertThrows(NullPointerException.class, () -> SwitchExpressionsExample.letters(null));
    }

    /** throw inside a switch expression arm. */
    @Test
    void dayOf() {
        assertEquals(Day.SUNDAY, SwitchExpressionsExample.dayOf(7));
        assertThrows(IllegalArgumentException.class, () -> SwitchExpressionsExample.dayOf(0));
    }

    /** Arrow statement: exactly one arm runs (no fall-through). */
    @Test
    void planHasNoFallThrough() {
        assertEquals(List.of("rest"), SwitchExpressionsExample.plan(Day.SUNDAY));
        assertEquals(List.of("work", "celebrate"), SwitchExpressionsExample.plan(Day.FRIDAY));
        assertEquals(List.of("work"), SwitchExpressionsExample.plan(Day.MONDAY));
        assertTrue(SwitchExpressionsExample.isWeekend(Day.SATURDAY));
        assertFalse(SwitchExpressionsExample.isWeekend(Day.FRIDAY));
    }

    /** A switch expression over an int without default is not exhaustive: compile error. */
    @Test
    void nonExhaustiveSwitchExpressionDoesNotCompile() {
        String source = "public class Snippet { static int f(int x) { return switch (x) { case 1 -> 10; case 2 -> 20; }; } }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW_OPTIONS).isEmpty());
    }

    /** Arrow and colon labels cannot be mixed in one switch. */
    @Test
    void mixingArrowAndColonDoesNotCompile() {
        String source = "public class Snippet { static int f(int x) { return switch (x) { case 1 -> 10; default: break 0; }; } }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW_OPTIONS).isEmpty());
    }
}
