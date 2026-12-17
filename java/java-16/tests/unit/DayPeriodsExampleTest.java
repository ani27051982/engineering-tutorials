package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java16.dayperiods.DayPeriodsExample;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link DayPeriodsExample}: the {@code B} pattern letter and
 * {@code appendDayPeriodText} in US English, away from the noon/midnight boundaries.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DayPeriodsExampleTest {

    @Test
    void periodsAcrossTheDay() {
        assertEquals("7:15 in the morning", DayPeriodsExample.friendly(LocalTime.of(7, 15)));
        assertEquals("2:00 in the afternoon", DayPeriodsExample.friendly(LocalTime.of(14, 0)));
        assertEquals("8:45 in the evening", DayPeriodsExample.friendly(LocalTime.of(20, 45)));
        assertEquals("3:00 at night", DayPeriodsExample.friendly(LocalTime.of(3, 0)));
    }

    @Test
    void builderStyles() {
        assertEquals("in the afternoon", DayPeriodsExample.period(LocalTime.of(16, 0), TextStyle.FULL, Locale.US));
        assertEquals("in the evening", DayPeriodsExample.period(LocalTime.of(18, 30), TextStyle.SHORT, Locale.US));
    }

    /** Other locales use their own CLDR words: the text is not English for German. */
    @Test
    void otherLocaleUsesItsOwnWords() {
        String german = DayPeriodsExample.period(LocalTime.of(9, 0), TextStyle.FULL, Locale.GERMAN);
        assertTrue(!german.isEmpty() && !german.contains("morning"), german);
    }
}
