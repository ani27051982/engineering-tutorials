package com.tutorials.java17.floatingpoint;

import java.io.PrintStream;

/**
 * Restore always-strict floating-point semantics (JEP 306, Java 17).
 *
 * <p>Java 1.2 relaxed floating point so that the old x87 FPU (80-bit registers) could be used at
 * full speed: intermediate results could have a wider exponent range, so the same expression might
 * give different results on different machines. The {@code strictfp} modifier forced the original
 * IEEE 754 semantics. Modern CPUs (SSE2 and later) do strict arithmetic at full speed, so Java 17
 * makes ALL floating-point operations strict again, everywhere:
 * <ul>
 *   <li>results are now the same on every platform, as Java originally promised;</li>
 *   <li>{@code strictfp} still compiles but has no effect; javac 17 warns by
 *       default, lint category {@code strictfp} ("as of release 17, all floating-point expressions are evaluated
 *       strictly and 'strictfp' is not required");</li>
 *   <li>{@code Math} vs {@code StrictMath} is unaffected: that is about library algorithms, not
 *       expression evaluation.</li>
 * </ul>
 * The classic example: {@code Double.MAX_VALUE * 2 / 2}. With a wider intermediate exponent the
 * product could stay finite and the result be {@code MAX_VALUE}; strict IEEE evaluation overflows to
 * {@code Infinity} first. The tests check the javac warning by compiling a snippet.
 *
 * @author Animesh Kumar Dubey
 */
public final class StrictFloatingPointExample {

    private StrictFloatingPointExample() {
    }

    /**
     * Overflow in an intermediate result, evaluated by default semantics (strict since 17).
     *
     * @param x a large value
     * @return {@code x * 2 / 2}
     */
    public static double doubleThenHalve(double x) {
        return x * 2 / 2;
    }

    /**
     * The same expression in a {@code strictfp} method: identical results since 17.
     *
     * @param x a large value
     * @return {@code x * 2 / 2}
     */
    @SuppressWarnings("strictfp") // javac 17 warns that the modifier is redundant; we keep it on purpose
    public static strictfp double doubleThenHalveStrict(double x) {
        return x * 2 / 2;
    }

    /**
     * Underflow in an intermediate result: halving the smallest subnormal gives exactly 0.
     *
     * @return {@code Double.MIN_VALUE / 2 * 2}
     */
    public static double halveThenDouble() {
        double tiny = Double.MIN_VALUE;
        return tiny / 2 * 2;
    }

    /**
     * A sum whose rounding is fully specified by IEEE 754 double arithmetic.
     *
     * @return {@code 0.1 + 0.2}
     */
    public static double pointOnePlusPointTwo() {
        return 0.1 + 0.2;
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Always-strict floating point (JEP 306, Java 17) ==");
        out.println("Double.MAX_VALUE * 2 / 2          = " + doubleThenHalve(Double.MAX_VALUE));
        out.println("same in a strictfp method         = " + doubleThenHalveStrict(Double.MAX_VALUE));
        out.println("Double.MIN_VALUE / 2 * 2          = " + halveThenDouble());
        out.println("0.1 + 0.2                         = " + pointOnePlusPointTwo());
        out.println("0.1 + 0.2 == 0.3                  = " + (pointOnePlusPointTwo() == 0.3));
        out.println("Math.sqrt(2) == StrictMath.sqrt(2) = " + (Math.sqrt(2) == StrictMath.sqrt(2))
                + " (sqrt is exactly rounded in both)");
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
