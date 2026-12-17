package com.tutorials.java13.reiwa;

import java.io.PrintStream;
import java.time.LocalDate;
import java.time.chrono.JapaneseDate;
import java.time.chrono.JapaneseEra;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;

/**
 * The Japanese era Reiwa and Unicode 12.1 (Java 13).
 *
 * <p>On 1 May 2019 Japan's era changed from Heisei to Reiwa. Java's Japanese calendar
 * ({@code java.time.chrono.JapaneseDate}) maps dates to eras, so it needed the new era:
 * Java 13 adds the public constant {@link JapaneseEra#REIWA} (updates of 8, 11 and 12 learned the
 * era too, but only Java 13 has the constant in its API). Unicode 12.1, which Java 13 supports,
 * added one character for it: U+32FF SQUARE ERA NAME REIWA.
 *
 * <p>Status: Standard (API constant and Unicode 12.1 data in Java 13).
 *
 * @author Animesh Kumar Dubey
 */
public final class ReiwaEraExample {

    /** U+32FF SQUARE ERA NAME REIWA, the only character added in Unicode 12.1. */
    public static final int SQUARE_ERA_NAME_REIWA = 0x32FF;

    private ReiwaEraExample() {
    }

    /** The Japanese era of an ISO date. */
    public static JapaneseEra eraOf(LocalDate date) {
        return JapaneseDate.from(date).getEra();
    }

    /** Year of the era: 1 May 2019 is Reiwa 1. */
    public static int yearOfEra(LocalDate date) {
        return JapaneseDate.from(date).get(java.time.temporal.ChronoField.YEAR_OF_ERA);
    }

    /** Formats a date in the Japanese calendar with English era names, e.g. "Reiwa 2-01-15". */
    public static String format(LocalDate date) {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("GGGG y-MM-dd", Locale.US)
                .withChronology(java.time.chrono.JapaneseChronology.INSTANCE);
        return formatter.format(date);
    }

    /** Prints the walkthrough; deterministic (fixed dates, fixed locale). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 13] JapaneseEra.REIWA and Unicode 12.1");
        LocalDate lastHeisei = LocalDate.of(2019, 4, 30);
        LocalDate firstReiwa = LocalDate.of(2019, 5, 1);
        out.println(lastHeisei + " -> era " + eraOf(lastHeisei) + ", year " + yearOfEra(lastHeisei));
        out.println(firstReiwa + " -> era " + eraOf(firstReiwa) + ", year " + yearOfEra(firstReiwa));
        out.println("JapaneseEra.REIWA.getValue() = " + JapaneseEra.REIWA.getValue()
                + ", English name = " + JapaneseEra.REIWA.getDisplayName(TextStyle.FULL, Locale.US));
        out.println("format(2020-01-15) = " + format(LocalDate.of(2020, 1, 15)));
        out.println(String.format("U+%04X defined=%b name=%s", SQUARE_ERA_NAME_REIWA,
                Character.isDefined(SQUARE_ERA_NAME_REIWA), Character.getName(SQUARE_ERA_NAME_REIWA)));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
