package com.tutorials.java25.mathapis;

import java.io.PrintStream;

/**
 * Exact integer power and unsigned multiplication in {@link Math} (Java 25 API additions):
 * {@code powExact(int|long, int)}, {@code unsignedPowExact(int|long, int)} and
 * {@code unsignedMultiplyExact(...)}. Like {@code addExact}/{@code multiplyExact} (Java 8) they
 * throw {@link ArithmeticException} on overflow instead of silently wrapping around.
 *
 * <p>The problem: {@code (int) Math.pow(3, 25)} goes through {@code double}, loses precision for
 * large results and clamps on overflow; a hand-written loop wraps silently. {@code powExact}
 * is exact and loud. The unsigned variants treat the bits as unsigned values, useful for hashing
 * and binary formats where a 32-bit value can be up to 2^32-1.
 *
 * @author Animesh Kumar Dubey
 */
public final class ExactArithmeticExample {

    private ExactArithmeticExample() {
    }

    /**
     * {@code base^exponent} or an exception.
     *
     * @param base the base
     * @param exponent the exponent, not negative
     * @return the exact power
     * @throws ArithmeticException if the result overflows an int or the exponent is negative
     */
    public static int power(int base, int exponent) {
        return Math.powExact(base, exponent);
    }

    /**
     * Unsigned power: the result is valid if it fits in 32 unsigned bits.
     *
     * @param base the base, read as unsigned
     * @param exponent the exponent, not negative
     * @return the result bits; print with {@link Integer#toUnsignedString(int)}
     * @throws ArithmeticException if the result exceeds 2^32 - 1
     */
    public static int unsignedPower(int base, int exponent) {
        return Math.unsignedPowExact(base, exponent);
    }

    /**
     * Unsigned multiplication with overflow check.
     *
     * @param a first factor, read as unsigned
     * @param b second factor, read as unsigned
     * @return the product bits
     * @throws ArithmeticException if the product exceeds 2^32 - 1
     */
    public static int unsignedMultiply(int a, int b) {
        return Math.unsignedMultiplyExact(a, b);
    }

    /**
     * Runs an operation and reports either the value or the exception type.
     *
     * @param op the operation
     * @return the value as text, or "ArithmeticException"
     */
    public static String attempt(java.util.function.IntSupplier op) {
        try {
            return String.valueOf(op.getAsInt());
        } catch (ArithmeticException e) {
            return "ArithmeticException";
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Math.powExact / unsignedPowExact / unsignedMultiplyExact (Java 25) ==");
        out.println("powExact(3, 19)            = " + attempt(() -> power(3, 19)));
        out.println("powExact(3, 20)            = " + attempt(() -> power(3, 20)) + "  (3^20 > Integer.MAX_VALUE)");
        out.println("(int) Math.pow(3, 20)      = " + (int) Math.pow(3, 20) + "  (silently clamped)");
        out.println("unsignedPowExact(2, 31)    = " + Integer.toUnsignedString(unsignedPower(2, 31)));
        out.println("unsignedPowExact(2, 32)    = " + attempt(() -> unsignedPower(2, 32)));
        out.println("unsignedMultiplyExact(65536, 65535) = " + Integer.toUnsignedString(unsignedMultiply(65536, 65535)));
        out.println("unsignedMultiplyExact(65536, 65536) = " + attempt(() -> unsignedMultiply(65536, 65536)));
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
