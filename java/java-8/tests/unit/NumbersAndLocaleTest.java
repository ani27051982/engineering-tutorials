package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java8.localematching.LocaleMatchingExample;
import com.tutorials.java8.numbers.ExactArithmeticExample;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ExactArithmeticExample} and {@link LocaleMatchingExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NumbersAndLocaleTest {

    @Test
    void exactArithmeticThrowsInsteadOfWrapping() {
        assertEquals(Integer.MIN_VALUE, ExactArithmeticExample.addWrapping(Integer.MAX_VALUE, 1));
        assertThrows(ArithmeticException.class, () -> ExactArithmeticExample.addChecked(Integer.MAX_VALUE, 1));
        assertEquals(3, ExactArithmeticExample.addChecked(1, 2));
        assertEquals(-1, ExactArithmeticExample.narrow(-1L));
        assertThrows(ArithmeticException.class, () -> ExactArithmeticExample.narrow(Integer.MAX_VALUE + 1L));
    }

    @Test
    void floorModStaysInRange() {
        assertEquals(6, ExactArithmeticExample.shiftWeekday(0, -1));
        assertEquals(0, ExactArithmeticExample.shiftWeekday(0, -14));
        assertEquals(2, ExactArithmeticExample.shiftWeekday(6, 3));
        assertEquals("-7 / 2 = -3, floorDiv(-7, 2) = -4; -7 % 2 = -1, floorMod(-7, 2) = 1",
                ExactArithmeticExample.floorVersusTruncation());
    }

    @Test
    void unsignedHelpers() {
        assertEquals("toUnsignedString(-1) = 4294967295, toUnsignedLong(-1) = 4294967295, parseUnsignedInt(\"4294967295\") = -1, "
                + "compareUnsigned(-1, 1) > 0: true, divideUnsigned(-1, 2) = 2147483647", ExactArithmeticExample.unsignedViews());
        assertThrows(NumberFormatException.class, () -> Integer.parseUnsignedInt("4294967296"));
    }

    @Test
    void acceptLanguageParsing() {
        assertEquals(Arrays.asList("fr-ch;q=1.0", "fr;q=0.9", "en;q=0.8"), LocaleMatchingExample.parse("fr-CH,fr;q=0.9,en;q=0.8"));
        assertThrows(IllegalArgumentException.class, () -> LocaleMatchingExample.parse("en;q=2"));
    }

    @Test
    void filterAndLookup() {
        assertEquals(Arrays.asList("fr-FR", "en-US", "en-GB"), LocaleMatchingExample.filter("fr-CH,fr;q=0.9,en;q=0.8"));
        assertEquals("en-GB", LocaleMatchingExample.lookup("en-GB,en;q=0.5"));
        assertEquals("none", LocaleMatchingExample.lookup("ja"));
        // Lookup only shortens the request (fr-CH, then fr); it never extends fr to the supported fr-FR.
        assertEquals("none", LocaleMatchingExample.lookup("fr-CH,fr;q=0.9,en;q=0.8"));
    }
}
