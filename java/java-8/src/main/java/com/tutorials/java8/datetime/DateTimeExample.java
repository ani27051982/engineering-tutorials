package com.tutorials.java8.datetime;

import java.io.PrintStream;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Month;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.Date;
import java.util.Locale;

/**
 * The {@code java.time} API (JEP 150 "Date &amp; Time API", Standard in Java 8), designed after
 * Joda-Time.
 *
 * <p><strong>Problem solved:</strong> {@code java.util.Date} and {@code Calendar} are mutable (so
 * not thread-safe), count months from 0, mix "a point in time" with "a calendar date", and
 * {@code SimpleDateFormat} is not thread-safe either. {@code java.time} types are immutable and
 * thread-safe, and each one models exactly one concept:
 * <ul>
 *   <li>{@link Instant}: a point on the UTC time-line (machine time).</li>
 *   <li>{@link LocalDate}, {@link LocalTime}, {@link LocalDateTime}: wall-clock values with no zone
 *       ("my birthday", "9:00 every day").</li>
 *   <li>{@link ZonedDateTime}, {@link OffsetDateTime}: a local date-time plus a zone / fixed offset.</li>
 *   <li>{@link Duration} (seconds + nanos, time-based) vs {@link Period} (years, months, days,
 *       date-based).</li>
 *   <li>{@link DateTimeFormatter}: immutable, thread-safe formatting and parsing.</li>
 *   <li>{@link Clock}: an injectable source of "now", so code that needs the time stays testable.</li>
 * </ul>
 * Everything below uses fixed dates, fixed offsets or a {@code Clock.fixed}, so the output never
 * depends on when or where it runs.
 *
 * @author Animesh Kumar Dubey
 */
public final class DateTimeExample {

    /** A fixed instant used as "now" in examples: 2014-03-18T10:15:30Z (Java 8's release day). */
    public static final Instant JAVA8_RELEASE = Instant.parse("2014-03-18T10:15:30Z");

    private DateTimeExample() {
    }

    /**
     * Code that needs "today" should take a Clock; production passes {@code Clock.systemUTC()},
     * tests pass {@code Clock.fixed(...)}.
     *
     * @param clock the clock to read
     * @return today's date in the clock's zone
     */
    public static LocalDate today(Clock clock) {
        return LocalDate.now(clock);
    }

    /**
     * Date arithmetic is explicit and immutable: plus/minus/with return new objects.
     *
     * @param date the starting date
     * @return a description of several derived dates
     */
    public static String dateArithmetic(LocalDate date) {
        LocalDate nextMonth = date.plusMonths(1);
        LocalDate lastDayOfMonth = date.with(TemporalAdjusters.lastDayOfMonth());
        LocalDate nextFriday = date.with(TemporalAdjusters.next(DayOfWeek.FRIDAY));
        // Months are 1-based in java.time (Calendar used 0 for January).
        return "date=" + date + " (" + date.getDayOfWeek() + "), +1 month=" + nextMonth
                + ", end of month=" + lastDayOfMonth + ", next Friday=" + nextFriday
                + ", month value=" + date.getMonthValue();
    }

    /**
     * plusMonths clamps to the last valid day instead of overflowing.
     *
     * @return Jan 31 + 1 month in a leap year and in a common year
     */
    public static String monthEndClamping() {
        return "2016-01-31 +1 month = " + LocalDate.of(2016, 1, 31).plusMonths(1)
                + ", 2015-01-31 +1 month = " + LocalDate.of(2015, 1, 31).plusMonths(1);
    }

    /**
     * Period (calendar) and ChronoUnit.between (exact count of one unit).
     *
     * @param from start date
     * @param to end date
     * @return the period and the total days between the dates
     */
    public static String between(LocalDate from, LocalDate to) {
        Period p = Period.between(from, to);
        long days = ChronoUnit.DAYS.between(from, to);
        return "Period=" + p + " (" + p.getYears() + "y " + p.getMonths() + "m " + p.getDays() + "d), days=" + days;
    }

    /**
     * Duration is time-based: hours, minutes, seconds.
     *
     * @param start start time
     * @param end end time
     * @return the duration in ISO-8601 form and in minutes
     */
    public static String duration(LocalTime start, LocalTime end) {
        Duration d = Duration.between(start, end);
        return "Duration=" + d + " = " + d.toMinutes() + " minutes";
    }

    /**
     * Converting one instant to wall-clock time in two fixed offsets.
     *
     * @param instant the instant
     * @return the same instant at UTC+05:30 and UTC-08:00
     */
    public static String sameInstantTwoOffsets(Instant instant) {
        // Fixed offsets never change, so this output is stable on every machine and JDK.
        ZonedDateTime india = instant.atZone(ZoneOffset.ofHoursMinutes(5, 30));
        ZonedDateTime pacific = instant.atZone(ZoneOffset.ofHours(-8));
        return "UTC+05:30 -> " + india.toLocalDateTime() + ", UTC-08:00 -> " + pacific.toLocalDateTime()
                + ", same instant: " + india.toInstant().equals(pacific.toInstant());
    }

    /**
     * Region zones apply daylight-saving rules. On 2014-03-09, New York skipped 02:00-03:00.
     * Adding a Period of 1 day keeps the wall-clock time; adding a Duration of 24 hours does not.
     *
     * @return the two results
     */
    public static String dstPeriodVersusDuration() {
        ZonedDateTime beforeGap = ZonedDateTime.of(2014, 3, 8, 12, 0, 0, 0, ZoneId.of("America/New_York"));
        ZonedDateTime plusPeriod = beforeGap.plus(Period.ofDays(1));
        ZonedDateTime plusDuration = beforeGap.plus(Duration.ofHours(24));
        return "start=" + beforeGap.toOffsetDateTime() + ", +P1D=" + plusPeriod.toOffsetDateTime()
                + ", +PT24H=" + plusDuration.toOffsetDateTime();
    }

    /**
     * Formatting and parsing with a pattern; Locale.US makes month names deterministic.
     *
     * @param dateTime the value to format
     * @return the formatted text and the value parsed back
     */
    public static String formatAndParse(LocalDateTime dateTime) {
        // "uuuu" is the proleptic year; "yyyy" is year-of-era and needs an era in STRICT mode.
        DateTimeFormatter f = DateTimeFormatter.ofPattern("EEE, d MMM uuuu HH:mm", Locale.US);
        String text = dateTime.format(f);
        LocalDateTime back = LocalDateTime.parse(text, f);
        return "formatted='" + text + "', ISO=" + dateTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                + ", parsed back equals: " + back.equals(dateTime);
    }

    /**
     * Parsing errors are reported with a {@link DateTimeParseException} that points at the problem.
     *
     * @param text a date in ISO format, e.g. 2014-03-18
     * @return the parsed date, or the error message
     */
    public static String parseOrError(String text) {
        try {
            return "parsed " + LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            return "DateTimeParseException at index " + e.getErrorIndex();
        }
    }

    /**
     * Interop with legacy java.util.Date via Instant (Date.from / toInstant were added in Java 8).
     *
     * @param instant an instant
     * @return the epoch milliseconds of the round-tripped Date
     */
    public static long legacyRoundTrip(Instant instant) {
        Date legacy = Date.from(instant);
        return legacy.toInstant().toEpochMilli();
    }

    /**
     * YearMonth and Month model partial dates.
     *
     * @return how many days February 2016 and February 2014 have
     */
    public static String februaryLengths() {
        return "Feb 2016 has " + YearMonth.of(2016, Month.FEBRUARY).lengthOfMonth()
                + " days, Feb 2014 has " + YearMonth.of(2014, Month.FEBRUARY).lengthOfMonth() + " days";
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== java.time (JEP 150, Standard in Java 8) ==");
        Clock fixed = Clock.fixed(JAVA8_RELEASE, ZoneOffset.UTC);
        LocalDate today = today(fixed);
        out.println("today from Clock.fixed: " + today + ", Instant.now(clock)=" + Instant.now(fixed));
        out.println(dateArithmetic(today));
        out.println(monthEndClamping());
        out.println(between(LocalDate.of(2014, 3, 18), LocalDate.of(2017, 9, 21)));
        out.println(duration(LocalTime.of(9, 15), LocalTime.of(17, 45)));
        out.println(sameInstantTwoOffsets(JAVA8_RELEASE));
        out.println(dstPeriodVersusDuration());
        out.println(formatAndParse(LocalDateTime.of(2014, 3, 18, 10, 15)));
        out.println(parseOrError("2014-03-18") + " / " + parseOrError("2014-13-01") + " / " + parseOrError("2014/03/18"));
        out.println("legacy Date round trip millis: " + legacyRoundTrip(JAVA8_RELEASE));
        out.println(februaryLengths());
        out.println("OffsetDateTime: " + OffsetDateTime.of(2014, 3, 18, 10, 15, 30, 0, ZoneOffset.ofHours(2)));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
