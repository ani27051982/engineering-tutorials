package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java22.coreapis.CoreApisExample;
import java.time.LocalDate;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link CoreApisExample}: Class.forPrimitiveName, UTF-32 constants,
 * equiDoubles and the CLDR era names.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CoreApisExampleTest {

    /** Class.forPrimitiveName resolves all nine primitive names, void included. */
    @Test
    void forPrimitiveNameKnowsAllNinePrimitives() {
        for (Class<?> type : new Class<?>[] {boolean.class, byte.class, char.class, short.class, int.class,
                long.class, float.class, double.class, void.class}) {
            assertEquals(type, CoreApisExample.primitive(type.getName()));
        }
    }

    /** Edge case: wrapper and class names are not primitive names, so the result is null. */
    @Test
    void forPrimitiveNameReturnsNullForOtherNames() {
        assertNull(CoreApisExample.primitive("Integer"));
        assertNull(CoreApisExample.primitive("java.lang.String"));
    }

    /** The new UTF_32 charset constant encodes every code point in four bytes, emoji included. */
    @Test
    void utf32UsesFourBytesPerCodePoint() {
        assertEquals(0, CoreApisExample.utf32Bytes(""));
        assertEquals(12, CoreApisExample.utf32Bytes("ab\uD83D\uDE00"));
    }

    /** RandomGenerator.equiDoubles stays inside the requested bounds. */
    @Test
    void equiDoublesRespectBounds() {
        assertTrue(CoreApisExample.equiDoublesStayInRange(1, -5, 5, 10_000));
    }

    /** CLDR era names in Locale.ROOT: CE and BCE instead of AD and BC. */
    @Test
    void rootLocaleEraNames() {
        assertEquals("CE", CoreApisExample.rootEra(LocalDate.of(1, 1, 1)));
        assertEquals("BCE", CoreApisExample.rootEra(LocalDate.of(0, 12, 31))); // proleptic year 0 = 1 BCE
    }
}
