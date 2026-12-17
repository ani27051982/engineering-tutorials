package com.tutorials.java16.dayperiods;

import java.io.PrintStream;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.TextStyle;
import java.util.Locale;

/**
 * Day periods in {@code java.time} formatting (STANDARD API, new in Java 16).
 *
 * <p>Besides AM/PM ({@code a}), the Unicode CLDR defines locale-specific <em>day periods</em>
 * such as "in the morning", "in the afternoon", "at night", "noon" and "midnight". Java 16 adds:
 * <ul>
 *   <li>the pattern letter {@code B} in {@link DateTimeFormatter#ofPattern(String, Locale)}:
 *       {@code B} = short, {@code BBBB} = full, {@code BBBBB} = narrow;</li>
 *   <li>{@link DateTimeFormatterBuilder#appendDayPeriodText(TextStyle)} for builder users.</li>
 * </ul>
 * Use it for friendly, conversational times ("3:00 in the afternoon"), not for machine formats.
 * The exact words come from CLDR data and depend on the locale, so always pass a Locale.
 *
 * @author Animesh Kumar Dubey
 */
public final class DayPeriodsExample {

    /** {@code h:mm B} in US English, e.g. "8:00 in the morning". */
    private static final DateTimeFormatter FRIENDLY = DateTimeFormatter.ofPattern("h:mm B", Locale.US);

    private DayPeriodsExample() {
    }

    /**
     * Formats a time with the short day period.
     *
     * @param time a time of day
     * @return e.g. {@code "3:00 in the afternoon"}
     */
    public static String friendly(LocalTime time) {
        return FRIENDLY.format(time);
    }

    /**
     * Formats only the day period, built with the new builder method.
     *
     * @param time   a time of day
     * @param style  FULL, SHORT or NARROW
     * @param locale the locale whose CLDR data is used
     * @return the day period text
     */
    public static String period(LocalTime time, TextStyle style, Locale locale) {
        DateTimeFormatter formatter = new DateTimeFormatterBuilder()
                .appendDayPeriodText(style)
                .toFormatter(locale);
        return formatter.format(time);
    }

    /**
     * Prints a deterministic walkthrough (only times well inside each period are used; the
     * boundaries "noon"/"midnight" are where locale data has changed between JDK versions).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Day periods, pattern letter B (Java 16) ==");
        for (int hour : new int[]{8, 10, 15, 19, 23}) {
            LocalTime time = LocalTime.of(hour, 30);
            out.println(String.format(Locale.ROOT, "%02d:30 -> %-24s (with a: %s)",
                    hour, friendly(time), DateTimeFormatter.ofPattern("h:mm a", Locale.US).format(time)));
        }
        out.println("FULL  style at 09:00 = " + period(LocalTime.of(9, 0), TextStyle.FULL, Locale.US));
        out.println("SHORT style at 21:30 = " + period(LocalTime.of(21, 30), TextStyle.SHORT, Locale.US));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
