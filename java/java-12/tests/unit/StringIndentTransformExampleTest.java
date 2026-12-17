package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java12.stringapi.StringIndentTransformExample;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StringIndentTransformExample}: indent in both directions, line-ending
 * normalisation, and transform chains.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StringIndentTransformExampleTest {

    /** Positive indent adds spaces to every line and a final newline. */
    @Test
    void indentAddsSpaces() {
        assertEquals("  a\n  b\n", StringIndentTransformExample.indent("a\nb", 2));
    }

    /** Negative indent removes at most n leading whitespace characters per line. */
    @Test
    void negativeIndentRemovesAtMostN() {
        assertEquals("  a\nb\nc\n", StringIndentTransformExample.indent("    a\n  b\nc", -2));
        assertEquals("x\n", StringIndentTransformExample.indent("\tx", -4), "a tab counts as one character");
    }

    /** indent(0) only normalises line endings. */
    @Test
    void indentZeroNormalises() {
        assertEquals("a\nb\nc\n", StringIndentTransformExample.indent("a\r\nb\rc", 0));
        assertEquals("", StringIndentTransformExample.indent("", 4), "empty text stays empty");
    }

    /** section nests the body two spaces deep. */
    @Test
    void section() {
        assertEquals("db:\n  url: x\n", StringIndentTransformExample.section("db", "url: x"));
    }

    /** transform chains our own functions fluently. */
    @Test
    void transformChains() {
        assertEquals("/posts/hello-world", StringIndentTransformExample.url("  Hello, World!  "));
        assertEquals("/posts/", StringIndentTransformExample.url("!!!"));
        assertEquals(3, StringIndentTransformExample.wordCount(" a  b c "));
        assertEquals(0, StringIndentTransformExample.wordCount("   "));
    }

    /** The pipeline applies steps in order; no steps returns the input. */
    @Test
    void pipeline() {
        assertEquals("AB!", StringIndentTransformExample.pipeline(" ab ",
                List.of(String::strip, s -> s.toUpperCase(Locale.ROOT), s -> s + "!")));
        assertEquals(" x ", StringIndentTransformExample.pipeline(" x ", List.of()));
    }
}
