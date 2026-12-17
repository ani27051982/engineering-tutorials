package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java8.datetime.DateTimeExample;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link DateTimeExample}: fixed clocks, date arithmetic and clamping,
 * Period vs Duration, offsets, formatting/parsing and legacy interop.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DateTimeTest {

    @Test
    void fixedClockMakesTodayTestable() {
        Clock clock = Clock.fixed(Instant.parse("2020-02-29T23:30:00Z"), ZoneOffset.UTC);
        assertEquals(LocalDate.of(2020, 2, 29), DateTimeExample.today(clock));
        // The same instant is already the next day at UTC+1.
        assertEquals(LocalDate.of(2020, 3, 1), DateTimeExample.today(clock.withZone(ZoneOffset.ofHours(1))));
    }

    @Test
    void arithmeticAndAdjusters() {
        assertEquals("date=2014-03-18 (TUESDAY), +1 month=2014-04-18, end of month=2014-03-31, "
                + "next Friday=2014-03-21, month value=3", DateTimeExample.dateArithmetic(LocalDate.of(2014, 3, 18)));
    }

    @Test
    void plusMonthsClampsToMonthEnd() {
        assertEquals("2016-01-31 +1 month = 2016-02-29, 2015-01-31 +1 month = 2015-02-28",
                DateTimeExample.monthEndClamping());
    }

    @Test
    void periodAndDaysBetween() {
        assertEquals("Period=P3Y6M3D (3y 6m 3d), days=1283",
                DateTimeExample.between(LocalDate.of(2014, 3, 18), LocalDate.of(2017, 9, 21)));
        // Negative direction gives a negative period.
        assertTrue(DateTimeExample.between(LocalDate.of(2014, 3, 2), LocalDate.of(2014, 3, 1)).contains("days=-1"));
    }

    @Test
    void durationBetweenTimes() {
        assertEquals("Duration=PT8H30M = 510 minutes", DateTimeExample.duration(LocalTime.of(9, 15), LocalTime.of(17, 45)));
    }

    @Test
    void offsetsShowSameInstant() {
        assertTrue(DateTimeExample.sameInstantTwoOffsets(DateTimeExample.JAVA8_RELEASE).endsWith("same instant: true"));
    }

    @Test
    void periodKeepsWallClockAcrossDstButDurationDoesNot() {
        String s = DateTimeExample.dstPeriodVersusDuration();
        assertTrue(s.contains("+P1D=2014-03-09T12:00-04:00"), s);
        assertTrue(s.contains("+PT24H=2014-03-09T13:00-04:00"), s);
    }

    @Test
    void formatParseRoundTripAndErrors() {
        assertTrue(DateTimeExample.formatAndParse(LocalDateTime.of(2014, 3, 18, 10, 15))
                .startsWith("formatted='Tue, 18 Mar 2014 10:15'"));
        assertEquals("parsed 2014-03-18", DateTimeExample.parseOrError("2014-03-18"));
        assertEquals("DateTimeParseException at index 4", DateTimeExample.parseOrError("2014/03/18"));
        assertEquals("DateTimeParseException at index 0", DateTimeExample.parseOrError("2014-02-30"));
    }

    @Test
    void legacyDateInterop() {
        assertEquals(DateTimeExample.JAVA8_RELEASE.toEpochMilli(), DateTimeExample.legacyRoundTrip(DateTimeExample.JAVA8_RELEASE));
        assertEquals("Feb 2016 has 29 days, Feb 2014 has 28 days", DateTimeExample.februaryLengths());
    }
}
