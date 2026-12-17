package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java22.listformat.ListFormatExample;
import java.text.ListFormat;
import java.text.ParseException;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ListFormatExample} (java.text.ListFormat, new in Java 22).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ListFormatExampleTest {

    /** English FULL STANDARD style uses the serial (Oxford) comma. */
    @Test
    void englishAndListUsesSerialComma() {
        assertEquals("a, b, and c", ListFormatExample.andList(List.of("a", "b", "c")));
    }

    /** Two items need no comma; one item is printed as is. */
    @Test
    void twoAndOneItems() {
        assertEquals("a and b", ListFormatExample.andList(List.of("a", "b")));
        assertEquals("a", ListFormatExample.andList(List.of("a")));
    }

    /** Type.OR joins with or. */
    @Test
    void orList() {
        assertEquals("x, y, or z", ListFormatExample.orList(List.of("x", "y", "z")));
    }

    /** German uses und and no serial comma: the patterns come from CLDR. */
    @Test
    void germanUsesUndWithoutComma() {
        assertEquals("a, b und c",
                ListFormatExample.format(List.of("a", "b", "c"), Locale.GERMAN, ListFormat.Type.STANDARD, ListFormat.Style.FULL));
    }

    /** parse() turns a formatted list back into its items. */
    @Test
    void parseRoundTrips() throws ParseException {
        assertEquals(List.of("a", "b", "c"), ListFormatExample.parseAndList("a, b, and c"));
    }

    /** Error path: an empty list cannot be formatted. */
    @Test
    void emptyListIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> ListFormatExample.andList(List.of()));
    }
}
