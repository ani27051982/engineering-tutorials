package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java14.switchexpressions.SwitchExpressionsExample;
import com.tutorials.java14.switchexpressions.SwitchExpressionsExample.Ticket;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Unit tests for standard switch expressions (JEP 361): values, yield, fall-through in colon
 * groups, error paths, and the compile-time rules checked by compiling small snippets WITHOUT
 * {@code --enable-preview} (the point of Java 14: it is standard now).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SwitchExpressionsExampleTest {

    /** Plain javac options for this release: no preview flag. */
    private static final String[] STANDARD = {"--release", "14"};

    /** Each constant has its price; STAFF travels free. */
    @Test
    void prices() {
        assertEquals(1_200, SwitchExpressionsExample.priceInCents(Ticket.SECOND));
        assertEquals(0, SwitchExpressionsExample.priceInCents(Ticket.STAFF));
    }

    /** The yielding block adds a distance-based part; STAFF ignores the distance. */
    @Test
    void fares() {
        assertEquals(1_200 + 10 * 100, SwitchExpressionsExample.fareInCents(Ticket.SECOND, 100));
        assertEquals(2_900 + 25 * 10, SwitchExpressionsExample.fareInCents(Ticket.FIRST, 10));
        assertEquals(0, SwitchExpressionsExample.fareInCents(Ticket.STAFF, -5), "STAFF arm never checks the distance");
    }

    /** A throw arm inside the switch expression. */
    @Test
    void negativeDistanceIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SwitchExpressionsExample.fareInCents(Ticket.SLEEPER, -1));
    }

    /** Colon groups: PATCH falls through into POST's group; unknown verbs hit default. */
    @Test
    void verbKinds() {
        assertEquals("safe", SwitchExpressionsExample.httpVerbKind("HEAD"));
        assertEquals("idempotent", SwitchExpressionsExample.httpVerbKind("PUT"));
        assertEquals("not idempotent", SwitchExpressionsExample.httpVerbKind("PATCH"), "RFC 5789: a retry may apply it twice");
        assertEquals("not idempotent", SwitchExpressionsExample.httpVerbKind("POST"));
        assertEquals("unknown", SwitchExpressionsExample.httpVerbKind("get"), "string cases are case sensitive");
    }

    /** Arrow cases in a statement never fall through; SECOND gets nothing. */
    @Test
    void perks() {
        assertEquals(List.of("lounge"), SwitchExpressionsExample.perks(Ticket.FIRST));
        assertEquals(List.of("lounge", "any train"), SwitchExpressionsExample.perks(Ticket.STAFF));
        assertTrue(SwitchExpressionsExample.perks(Ticket.SECOND).isEmpty());
    }

    /** A null selector still throws NPE (case null only arrives in Java 21). */
    @Test
    void nullSelectorThrows() {
        assertThrows(NullPointerException.class, () -> SwitchExpressionsExample.priceInCents(null));
        assertThrows(NullPointerException.class, () -> SwitchExpressionsExample.httpVerbKind(null));
    }

    /** yield compiles with no preview flag in Java 14. */
    @Test
    void yieldCompilesWithoutPreviewFlag() {
        String source = "public class Snippet { int f(int x) { return switch (x) { case 1 -> 10; default -> { yield 0; } }; } }";
        assertTrue(InMemoryCompiler.errors("Snippet", source, STANDARD).isEmpty());
    }

    /** A switch expression over int without default is not exhaustive: compile error. */
    @Test
    void missingDefaultIsACompileError() {
        String source = "public class Snippet { int f(int x) { return switch (x) { case 1 -> 10; }; } }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, STANDARD).isEmpty());
    }

    /** Arrow and colon labels cannot be mixed in one switch. */
    @Test
    void mixingArrowAndColonIsACompileError() {
        String source = "public class Snippet { int f(int x) { return switch (x) { case 1 -> 10; default: yield 0; }; } }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, STANDARD).isEmpty());
    }
}
