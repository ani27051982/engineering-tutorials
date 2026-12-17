package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java12.compactnumber.CompactNumberExample;
import java.text.NumberFormat;
import java.text.ParseException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link CompactNumberExample} (Locale.US is fixed inside the example).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CompactNumberExampleTest {

    /** SHORT style. */
    @Test
    void shortStyle() {
        assertEquals("999", CompactNumberExample.format(999, NumberFormat.Style.SHORT));
        assertEquals("1K", CompactNumberExample.format(1_000, NumberFormat.Style.SHORT));
        assertEquals("1M", CompactNumberExample.format(1_250_000, NumberFormat.Style.SHORT));
        assertEquals("1B", CompactNumberExample.format(1_000_000_000L, NumberFormat.Style.SHORT));
    }

    /** LONG style. */
    @Test
    void longStyle() {
        assertEquals("1 thousand", CompactNumberExample.format(1_000, NumberFormat.Style.LONG));
        assertEquals("2 million", CompactNumberExample.format(1_750_000, NumberFormat.Style.LONG));
    }

    /** Fraction digits are off by default and can be enabled. */
    @Test
    void fractionDigits() {
        assertEquals("2M", CompactNumberExample.format(1_750_000, NumberFormat.Style.SHORT));
        assertEquals("1.8M", CompactNumberExample.format(1_750_000, 1));
        assertEquals("1.75M", CompactNumberExample.format(1_750_000, 2));
    }

    /** Parsing compact text, and the error path. */
    @Test
    void parse() throws ParseException {
        assertEquals(5_000L, CompactNumberExample.parse("5K").longValue());
        assertEquals(2_000_000L, CompactNumberExample.parse("2M").longValue());
        assertThrows(ParseException.class, () -> CompactNumberExample.parse("lots"));
    }
}
