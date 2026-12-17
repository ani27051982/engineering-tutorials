package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java13.reiwa.ReiwaEraExample;
import java.time.LocalDate;
import java.time.chrono.JapaneseEra;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ReiwaEraExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ReiwaEraExampleTest {

    /** The era boundary is 1 May 2019. */
    @Test
    void boundary() {
        assertEquals(JapaneseEra.HEISEI, ReiwaEraExample.eraOf(LocalDate.of(2019, 4, 30)));
        assertEquals(JapaneseEra.REIWA, ReiwaEraExample.eraOf(LocalDate.of(2019, 5, 1)));
        assertEquals(31, ReiwaEraExample.yearOfEra(LocalDate.of(2019, 4, 30)));
        assertEquals(1, ReiwaEraExample.yearOfEra(LocalDate.of(2019, 5, 1)));
    }

    /** Formatting with era names. */
    @Test
    void format() {
        assertEquals("Reiwa 2-01-15", ReiwaEraExample.format(LocalDate.of(2020, 1, 15)));
        assertEquals("Heisei 1-01-08", ReiwaEraExample.format(LocalDate.of(1989, 1, 8)));
    }

    /** Unicode 12.1's only new character. */
    @Test
    void squareEraName() {
        assertTrue(Character.isDefined(ReiwaEraExample.SQUARE_ERA_NAME_REIWA));
        assertEquals("SQUARE ERA NAME REIWA", Character.getName(ReiwaEraExample.SQUARE_ERA_NAME_REIWA));
    }
}
