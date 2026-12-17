package com.tutorials.java8.numbers;

import java.io.PrintStream;

/**
 * Overflow-safe and unsigned arithmetic (Java 8 additions to {@link Math}, {@link Integer} and
 * {@link Long}; part of the core-library work in JEP 109's release, Standard in Java 8).
 *
 * <ul>
 *   <li>{@code Math.addExact}, {@code subtractExact}, {@code multiplyExact},
 *       {@code incrementExact}, {@code negateExact}, {@code toIntExact}: throw
 *       {@link ArithmeticException} instead of silently wrapping around on overflow. Use them for
 *       money, sizes and counters where a wrapped value would be a silent bug.</li>
 *   <li>{@code Math.floorDiv} / {@code floorMod}: round towards negative infinity, so
 *       {@code floorMod(-1, 7) == 6} (the % operator gives -1). Right for clock and calendar
 *       arithmetic ("what weekday is 1 day before Monday?").</li>
 *   <li>Unsigned helpers: {@code Integer.toUnsignedString}, {@code parseUnsignedInt},
 *       {@code compareUnsigned}, {@code divideUnsigned}, {@code toUnsignedLong}: treat the 32 bits
 *       as 0..4294967295, useful for protocols and hashes coming from other languages.</li>
 *   <li>Static helpers for method references: {@code Integer.sum/max/min},
 *       {@code Integer.hashCode(int)}, {@code Boolean.logicalXor}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ExactArithmeticExample {

    private ExactArithmeticExample() {
    }

    /**
     * Adds two ints the old way: wraps silently.
     *
     * @param a first
     * @param b second
     * @return a + b, possibly wrapped
     */
    public static int addWrapping(int a, int b) {
        return a + b;
    }

    /**
     * Adds two ints with overflow detection.
     *
     * @param a first
     * @param b second
     * @return a + b
     * @throws ArithmeticException on int overflow
     */
    public static int addChecked(int a, int b) {
        return Math.addExact(a, b);
    }

    /**
     * Narrows a long to an int only if it fits.
     *
     * @param value the long
     * @return the same value as an int
     * @throws ArithmeticException if it does not fit
     */
    public static int narrow(long value) {
        return Math.toIntExact(value);
    }

    /**
     * Day-of-week arithmetic with floorMod: 0=Mon ... 6=Sun.
     *
     * @param day today's index (0..6)
     * @param delta days to move (may be negative)
     * @return the resulting index, always in 0..6
     */
    public static int shiftWeekday(int day, int delta) {
        return Math.floorMod(day + delta, 7);
    }

    /**
     * Compares {@code %} with floorMod and {@code /} with floorDiv for a negative dividend.
     *
     * @return the four results for -7 and 2
     */
    public static String floorVersusTruncation() {
        return "-7 / 2 = " + (-7 / 2) + ", floorDiv(-7, 2) = " + Math.floorDiv(-7, 2)
                + "; -7 % 2 = " + (-7 % 2) + ", floorMod(-7, 2) = " + Math.floorMod(-7, 2);
    }

    /**
     * Unsigned views of the int -1 (all 32 bits set).
     *
     * @return several unsigned interpretations
     */
    public static String unsignedViews() {
        int allBits = -1;
        return "toUnsignedString(-1) = " + Integer.toUnsignedString(allBits)
                + ", toUnsignedLong(-1) = " + Integer.toUnsignedLong(allBits)
                + ", parseUnsignedInt(\"4294967295\") = " + Integer.parseUnsignedInt("4294967295")
                + ", compareUnsigned(-1, 1) > 0: " + (Integer.compareUnsigned(allBits, 1) > 0)
                + ", divideUnsigned(-1, 2) = " + Integer.divideUnsigned(allBits, 2);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Exact and unsigned arithmetic (Standard in Java 8) ==");
        out.println("Integer.MAX_VALUE + 1 wrapping = " + addWrapping(Integer.MAX_VALUE, 1));
        try {
            addChecked(Integer.MAX_VALUE, 1);
        } catch (ArithmeticException e) {
            out.println("Math.addExact(MAX_VALUE, 1) -> ArithmeticException: " + e.getMessage());
        }
        out.println("toIntExact(42L) = " + narrow(42L));
        try {
            narrow(1L << 40);
        } catch (ArithmeticException e) {
            out.println("toIntExact(2^40) -> ArithmeticException: " + e.getMessage());
        }
        out.println("Monday(0) - 1 day = " + shiftWeekday(0, -1) + " (Sunday), Sunday(6) + 3 = " + shiftWeekday(6, 3));
        out.println(floorVersusTruncation());
        out.println(unsignedViews());
        out.println("Integer::sum as reducer: " + java.util.stream.IntStream.of(1, 2, 3).reduce(0, Integer::sum)
                + ", Integer.max(3, 9) = " + Integer.max(3, 9) + ", Boolean.logicalXor(true, false) = "
                + Boolean.logicalXor(true, false));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
