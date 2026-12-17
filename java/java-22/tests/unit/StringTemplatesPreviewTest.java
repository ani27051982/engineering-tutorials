package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java22.preview.stringtemplates.StringTemplatesExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StringTemplatesExample} (second PREVIEW in Java 22, JEP 459): STR, FMT, RAW
 * and a custom escaping processor.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StringTemplatesPreviewTest {

    /** STR evaluates the embedded expressions and concatenates. */
    @Test
    void strEvaluatesEmbeddedExpressions() {
        assertEquals("2 + 3 = 5", StringTemplatesExample.sum(2, 3));
        assertEquals("-1 + 1 = 0", StringTemplatesExample.sum(-1, 1));
    }

    /** FMT applies the format specifier before each embedded expression. */
    @Test
    void fmtAppliesFormatSpecifiers() {
        assertEquals("pear    |    0.50|  2", StringTemplatesExample.row("pear", 0.5, 2));
    }

    /** The processor sees values separately from fragments, so it can escape them. */
    @Test
    void customProcessorEscapesQuotes() {
        assertEquals("SELECT * FROM users WHERE name = 'x'' OR ''1''=''1'",
                StringTemplatesExample.findUser("x' OR '1'='1"));
    }

    /** A custom processor also handles a template without embedded values. */
    @Test
    void customProcessorWithoutValues() {
        assertEquals("plain", StringTemplatesExample.SQL_QUOTE."plain");
    }

    /** RAW gives the unprocessed StringTemplate: fragments and values separately. */
    @Test
    void rawKeepsFragmentsAndValuesApart() {
        assertEquals("fragments=[Hi , !] values=[Ann] interpolate()=Hi Ann!", StringTemplatesExample.rawParts("Ann"));
    }

    /** A null value is interpolated as the text null, like string concatenation. */
    @Test
    void nullValuesInterpolateAsTheWordNull() {
        String nothing = null;
        assertEquals("value: null", STR."value: \{nothing}");
    }
}
