package com.tutorials.java21.mathclamp;

import java.io.PrintStream;

/**
 * {@code Math.clamp} (new in Java 21): limit a value to a range in one call.
 *
 * <p>The usual hand-written version {@code Math.max(min, Math.min(max, value))} is easy to get
 * backwards (swap min/max and you silently get a constant). {@link Math#clamp} names the intent and
 * validates the range: it throws {@link IllegalArgumentException} if {@code min > max}.
 * There are four overloads: {@code long}, {@code float}, {@code double} and
 * {@link Math#clamp(long, int, int)}, which returns an {@code int}. The last one serves
 * {@code int} values too (they widen to {@code long}) and narrows a {@code long} safely
 * (no overflow surprise like {@code (int) 3_000_000_000L}).
 *
 * @author Animesh Kumar Dubey
 */
public final class MathClampExample {

    private MathClampExample() {
    }

    /**
     * Converts a percentage that may be out of range into 0..100.
     *
     * @param percent any value
     * @return the value limited to [0, 100]
     */
    public static int toPercent(int percent) {
        // clamp(long value, int min, int max) returns int; an int argument widens to long.
        return Math.clamp(percent, 0, 100);
    }

    /**
     * Narrows a long to an int, saturating instead of wrapping around.
     *
     * @param big any long
     * @return Integer.MIN_VALUE..Integer.MAX_VALUE
     */
    public static int saturatingToInt(long big) {
        return Math.clamp(big, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    /**
     * Clamps a double, e.g. an opacity.
     *
     * @param value any double
     * @return value limited to [0.0, 1.0]
     */
    public static double opacity(double value) {
        return Math.clamp(value, 0.0, 1.0);
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Math.clamp (Java 21) ==");
        out.println("toPercent(-5) = " + toPercent(-5) + ", toPercent(42) = " + toPercent(42)
                + ", toPercent(250) = " + toPercent(250));
        out.println("(int) 3_000_000_000L = " + (int) 3_000_000_000L + " (wraps around)");
        out.println("saturatingToInt(3_000_000_000L) = " + saturatingToInt(3_000_000_000L));
        out.println("opacity(1.7) = " + opacity(1.7) + ", opacity(-0.2) = " + opacity(-0.2));
        try {
            Math.clamp(5, 10, 1);
        } catch (IllegalArgumentException e) {
            out.println("Math.clamp(5, 10, 1) -> IllegalArgumentException (min > max)");
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
