package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java13.switchexpressions.SwitchYieldExample;
import com.tutorials.java13.textblocks.TextBlocksExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Regression tests for the two PREVIEW features of Java 13: the rules of text blocks (JEP 355)
 * and of {@code yield} (JEP 354) that are easy to get wrong or that differ from Java 12.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    /** javac options for snippets that use this release's preview features. */
    private static final String[] PREVIEW = {"--enable-preview", "--release", "13"};

    /** Closing delimiter on its own line: the string ends with a newline. */
    @Test
    void closingDelimiterOnOwnLineAddsTrailingNewline() {
        assertTrue(TextBlocksExample.json().endsWith("}\n"));
        assertFalse(TextBlocksExample.sql().endsWith("\n"));
    }

    /** Text blocks are constant expressions: equal ones are the same interned String. */
    @Test
    void textBlocksAreInternedLikeLiterals() {
        assertSame(TextBlocksExample.sql(), TextBlocksExample.sql());
        assertSame(TextBlocksExample.sql(), TextBlocksExample.sql().intern());
    }

    /** Trailing spaces are stripped before escapes are translated, so \040 survives. */
    @Test
    void octalEscapeKeepsATrailingSpace() {
        assertTrue(TextBlocksExample.withEscapes().contains("end: \n"));
    }

    /** The \s escape only arrives in Java 14's second preview: Java 13 rejects it. */
    @Test
    void spaceEscapeIsNotYetAvailableInJava13() {
        String source = "public class Snippet { String s = \"\"\"\n  a\\s\n  \"\"\"; }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW).isEmpty());
    }

    /** Java 12's "break value" was replaced: a switch expression may not be left with break. */
    @Test
    void breakWithValueIsRejectedInJava13() {
        String source = "public class Snippet { int f(int x) { return switch (x) { default -> { break 1; } }; } }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW).isEmpty());
    }

    /** A colon group of a switch expression must yield or throw: falling off the end is an error. */
    @Test
    void colonGroupMustYieldOrThrow() {
        String source = "public class Snippet { int f(int x) { return switch (x) { case 1: System.out.println(); default: yield 0; }; } }";
        // case 1 falls through into default, which yields: that is legal.
        assertTrue(InMemoryCompiler.errors("Snippet", source, PREVIEW).isEmpty());
        String noYield = "public class Snippet { int f(int x) { return switch (x) { case 1: yield 1; default: System.out.println(); }; } }";
        List<String> errors = InMemoryCompiler.errors("Snippet", noYield, PREVIEW);
        assertFalse(errors.isEmpty());
    }

    /** Colon-style groups still fall through, also in a switch expression. */
    @Test
    void colonGroupsStillFallThrough() {
        assertEquals(SwitchYieldExample.httpStatusText(302), SwitchYieldExample.httpStatusText(301));
    }
}
