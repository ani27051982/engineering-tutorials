package com.tutorials.java9.apiadditions;

import java.io.PrintStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Vector;
import java.util.stream.Collectors;

/**
 * Smaller java.time, math and utility additions in Java 9 (Standard).
 *
 * <ul>
 *   <li>{@code LocalDate.datesUntil(end[, step])}: a stream of dates, no more manual date loops.</li>
 *   <li>{@code LocalDate.ofInstant(instant, zone)}.</li>
 *   <li>{@code Duration.toDaysPart()/toHoursPart()/toMinutesPart()/toSecondsPart()}: the parts for
 *       "1d 2h 3m" display; {@code Duration.dividedBy(Duration)} ("how many 15-minute slots?") and
 *       {@code Duration.truncatedTo(unit)}.</li>
 *   <li>{@code Math.fma(a, b, c)}: fused multiply-add, {@code a*b+c} with a single rounding;
 *       {@code Math.multiplyExact(long, int)}, {@code Math.floorMod(long, int)}.</li>
 *   <li>{@code BigInteger.sqrt()} and {@code BigDecimal.sqrt(MathContext)}.</li>
 *   <li>{@code Enumeration.asIterator()}: bridges legacy APIs (Vector, Hashtable, ZipFile...).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class TimeAndMathAdditionsExample {

    private TimeAndMathAdditionsExample() {
    }

    /**
     * Every Monday-to-Friday date in a range, using datesUntil.
     *
     * @param from first date, inclusive
     * @param to last date, exclusive
     * @return weekday dates
     */
    public static List<LocalDate> weekdays(LocalDate from, LocalDate to) {
        return from.datesUntil(to)
                .filter(d -> d.getDayOfWeek().getValue() <= 5)
                .collect(Collectors.toList());
    }

    /**
     * datesUntil with a Period step.
     *
     * @param from first date
     * @param to exclusive end
     * @return the first day of each month in the range
     */
    public static List<LocalDate> monthly(LocalDate from, LocalDate to) {
        return from.datesUntil(to, Period.ofMonths(1)).collect(Collectors.toList());
    }

    /**
     * Human-readable duration using the new *Part methods.
     *
     * @param d the duration
     * @return e.g. "1d 02h 03m 04s"
     */
    public static String humanize(Duration d) {
        return String.format(java.util.Locale.ROOT, "%dd %02dh %02dm %02ds",
                d.toDaysPart(), d.toHoursPart(), d.toMinutesPart(), d.toSecondsPart());
    }

    /**
     * How many whole slots fit into a duration.
     *
     * @param total the total time
     * @param slot one slot
     * @return total / slot, rounded down
     */
    public static long slots(Duration total, Duration slot) {
        return total.dividedBy(slot);
    }

    /**
     * fma vs separate multiply and add: fma rounds once, which can change the result in the last bit.
     *
     * @return both results for a case where they differ
     */
    public static String fusedMultiplyAdd() {
        double a = 0.1;
        double b = 10;
        double c = -1;
        double separate = a * b + c; // a*b rounds to exactly 1.0, so the result is 0.0
        double fused = Math.fma(a, b, c); // exact 0.1*10 is slightly above 1, so a tiny positive remainder
        return "0.1*10-1 separate=" + separate + ", fma=" + fused;
    }

    /**
     * Integer square roots of big numbers.
     *
     * @return sqrt of 10^40 + 1 (BigInteger) and sqrt(2) to 20 digits (BigDecimal)
     */
    public static String bigRoots() {
        BigInteger big = BigInteger.TEN.pow(40).add(BigInteger.ONE);
        return "BigInteger.sqrt(10^40+1)=" + big.sqrt() + ", BigDecimal.sqrt(2, 20 digits)="
                + new BigDecimal(2).sqrt(new MathContext(20));
    }

    /**
     * Enumeration.asIterator on a legacy Vector.
     *
     * @return the elements read through the Iterator view
     */
    public static List<String> legacyEnumeration() {
        Vector<String> legacy = new Vector<>(List.of("x", "y", "z"));
        Enumeration<String> e = legacy.elements();
        Iterator<String> it = e.asIterator();
        List<String> out = new ArrayList<>();
        it.forEachRemaining(out::add);
        return out;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== java.time / math / util additions (Standard in Java 9) ==");
        out.println("weekdays 2017-09-21..2017-09-27: " + weekdays(LocalDate.of(2017, 9, 21), LocalDate.of(2017, 9, 27)));
        out.println("monthly from 2017-09-01 to 2018-01-01: " + monthly(LocalDate.of(2017, 9, 1), LocalDate.of(2018, 1, 1)));
        out.println("LocalDate.ofInstant(2017-09-21T23:30Z, +02:00) = "
                + LocalDate.ofInstant(Instant.parse("2017-09-21T23:30:00Z"), ZoneOffset.ofHours(2)));
        Duration d = Duration.ofDays(1).plusHours(2).plusMinutes(3).plusSeconds(4).plusMillis(567);
        out.println("humanize(" + d + ") = " + humanize(d) + ", truncatedTo(MINUTES) = " + d.truncatedTo(ChronoUnit.MINUTES));
        out.println("15-minute slots in 2h10m: " + slots(Duration.ofMinutes(130), Duration.ofMinutes(15)));
        out.println(fusedMultiplyAdd());
        out.println(bigRoots());
        out.println("multiplyExact(long,int) = " + Math.multiplyExact(3_000_000_000L, 3)
                + ", floorMod(-7L, 3) = " + Math.floorMod(-7L, 3));
        out.println("Enumeration.asIterator(): " + legacyEnumeration());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
