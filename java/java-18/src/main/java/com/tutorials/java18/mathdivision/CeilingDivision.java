package com.tutorials.java18.mathdivision;

import java.io.PrintStream;

/**
 * New in Java 18 (Standard, API): ceiling division and exact division in {@link Math} and
 * {@link StrictMath}.
 *
 * <p>Integer {@code /} in Java truncates toward zero, {@link Math#floorDiv} (Java 8) rounds
 * toward negative infinity, but rounding <em>up</em> ("how many pages of 10 rows do I need
 * for 31 rows?") was always hand-written as {@code (a + b - 1) / b}, which overflows near
 * {@code Integer.MAX_VALUE} and is wrong for negative numbers. Java 18 adds:
 * <ul>
 *   <li>{@link Math#ceilDiv(int, int)} (also long/int and long/long): rounds toward positive infinity;</li>
 *   <li>{@link Math#ceilMod(int, int)}: the matching remainder, so
 *       {@code ceilDiv(x, y) * y + ceilMod(x, y) == x};</li>
 *   <li>{@link Math#ceilDivExact}, {@link Math#floorDivExact} and {@link Math#divideExact}:
 *       throw {@link ArithmeticException} on the single overflowing case
 *       {@code MIN_VALUE / -1} instead of silently returning {@code MIN_VALUE};</li>
 *   <li>{@link Math#unsignedMultiplyHigh(long, long)}: the high 64 bits of an unsigned
 *       128-bit product (useful for hashing and big-number code).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class CeilingDivision {

    private CeilingDivision() {
    }

    /** Pages needed for {@code rows} rows of {@code pageSize}: the textbook use of ceilDiv. */
    public static int pagesNeeded(int rows, int pageSize) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive");
        }
        return Math.ceilDiv(rows, pageSize);
    }

    /** The old hand-written idiom, kept to show where it breaks (overflow near MAX_VALUE). */
    public static int pagesNeededOldIdiom(int rows, int pageSize) {
        return (rows + pageSize - 1) / pageSize;
    }

    /** All four roundings of {@code x / y} side by side: truncate, floor, ceil, and ceil's remainder. */
    public static String compare(int x, int y) {
        return String.format(java.util.Locale.ROOT, "%3d / %2d: truncate %3d, floorDiv %3d, ceilDiv %3d, ceilMod %3d",
                x, y, x / y, Math.floorDiv(x, y), Math.ceilDiv(x, y), Math.ceilMod(x, y));
    }

    /** {@code divideExact}: like {@code /} but throws on {@code MIN_VALUE / -1}. */
    public static int divideExact(int x, int y) {
        return Math.divideExact(x, y);
    }

    /** {@code ceilDivExact}: like {@code ceilDiv} but throws on overflow. */
    public static long ceilDivExact(long x, long y) {
        return Math.ceilDivExact(x, y);
    }

    /** High 64 bits of the unsigned product {@code a * b}. */
    public static long unsignedHigh(long a, long b) {
        return Math.unsignedMultiplyHigh(a, b);
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 18, API] Math.ceilDiv / ceilMod / *DivExact / unsignedMultiplyHigh");
        out.println(compare(7, 2));
        out.println(compare(-7, 2));
        out.println(compare(7, -2));
        out.println("pages for 31 rows of 10            = " + pagesNeeded(31, 10));
        out.println("pages for MAX_VALUE rows of 10     = " + pagesNeeded(Integer.MAX_VALUE, 10));
        out.println("old idiom for MAX_VALUE rows of 10 = " + pagesNeededOldIdiom(Integer.MAX_VALUE, 10) + " (overflowed)");
        out.println("Integer.MIN_VALUE / -1 with '/'    = " + (Integer.MIN_VALUE / -1) + " (silent overflow)");
        try {
            divideExact(Integer.MIN_VALUE, -1);
        } catch (ArithmeticException e) {
            out.println("Math.divideExact(MIN_VALUE, -1)    -> ArithmeticException");
        }
        out.println("StrictMath.ceilDiv(10L, 3L)        = " + StrictMath.ceilDiv(10L, 3L));
        out.println("unsignedMultiplyHigh(-1L, -1L)     = " + unsignedHigh(-1L, -1L)
                + " (0xFFFF...FFFF squared, high half = 2^64 - 2 as unsigned = -2 signed)");
        out.println("unsignedMultiplyHigh(1L << 63, 4L) = " + unsignedHigh(1L << 63, 4L));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
