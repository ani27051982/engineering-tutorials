package com.tutorials.java19.numerics;

import java.io.PrintStream;
import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * New in Java 19 (Standard, API): bit compress/expand, {@code Math.TAU}, floating-point
 * {@code PRECISION}, {@code BigInteger.parallelMultiply} and {@code BigDecimal.TWO}.
 *
 * <ul>
 *   <li>{@link Integer#compress(int, int)} / {@link Integer#expand(int, int)} (and the
 *       {@code Long} versions): gather the bits selected by a mask into the low end, or scatter
 *       low bits back to the mask positions. These are the x86 BMI2 {@code PEXT}/{@code PDEP}
 *       instructions, which HotSpot uses when the CPU has them. Handy for bit-packed formats.</li>
 *   <li>{@link Math#TAU} = 2&pi;, the full-circle constant.</li>
 *   <li>{@link Double#PRECISION} = 53 and {@link Float#PRECISION} = 24: significand bits
 *       including the hidden bit.</li>
 *   <li>{@link BigInteger#parallelMultiply(BigInteger)}: same result as {@code multiply}, but
 *       uses the common fork/join pool for very large numbers (thousands of digits).</li>
 *   <li>{@link BigDecimal#TWO}, joining ZERO, ONE and TEN.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class BitsAndNumbers {

    private BitsAndNumbers() {
    }

    /** Extracts the bits of {@code value} under {@code mask} into a compact low-order number. */
    public static int extractField(int value, int mask) {
        return Integer.compress(value, mask);
    }

    /** Places the low bits of {@code field} into the positions of {@code mask}. */
    public static int depositField(int field, int mask) {
        return Integer.expand(field, mask);
    }

    /** Packs (red, green, blue) 0..31 each into RGB565-style positions using expand. */
    public static int packRgb565(int red, int green, int blue) {
        return depositField(red, 0b11111_000000_00000) | depositField(green, 0b00000_111111_00000)
                | depositField(blue, 0b00000_000000_11111);
    }

    /** Circumference of a circle with the Java 19 constant. */
    public static double circumference(double radius) {
        return Math.TAU * radius;
    }

    /** {@code n!} as a BigInteger, multiplied with {@code parallelMultiply}. */
    public static BigInteger factorial(int n) {
        BigInteger result = BigInteger.ONE;
        for (int i = 2; i <= n; i++) {
            result = result.parallelMultiply(BigInteger.valueOf(i));
        }
        return result;
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 19, API] Integer.compress/expand, Math.TAU, PRECISION, parallelMultiply, BigDecimal.TWO");
        int value = 0b1011_0110;
        int mask = 0b1111_0000;
        out.println("compress(0b10110110, 0b11110000) = 0b" + Integer.toBinaryString(extractField(value, mask)));
        out.println("expand(0b1011, 0b11110000)       = 0b" + Integer.toBinaryString(depositField(0b1011, mask)));
        out.println("round trip expand(compress(v, m), m) == v & m : "
                + (depositField(extractField(value, mask), mask) == (value & mask)));
        out.println("packRgb565(31, 0, 1) = 0x" + Integer.toHexString(packRgb565(31, 0, 1)));
        out.println("Long.compress(-1L, 0xFF00L) = " + Long.compress(-1L, 0xFF00L));
        out.println("Math.TAU = " + Math.TAU + " (== 2 * Math.PI: " + (Math.TAU == 2 * Math.PI) + ")");
        out.println("circumference(1.0) = " + circumference(1.0));
        out.println("Double.PRECISION = " + Double.PRECISION + ", Float.PRECISION = " + Float.PRECISION);
        BigInteger big = factorial(30);
        out.println("30! with parallelMultiply = " + big);
        out.println("same as multiply: " + big.equals(big.divide(BigInteger.valueOf(30)).multiply(BigInteger.valueOf(30))));
        out.println("BigDecimal.TWO.pow(10) = " + BigDecimal.TWO.pow(10));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
