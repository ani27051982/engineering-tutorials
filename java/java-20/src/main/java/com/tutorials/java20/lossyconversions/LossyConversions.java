package com.tutorials.java20.lossyconversions;

import java.io.PrintStream;

/**
 * Java 20 (JVM / tooling, javac): the new lint {@code -Xlint:lossy-conversions} warns about
 * compound assignments that silently narrow.
 *
 * <p>A compound assignment {@code a op= b} means {@code a = (T) (a op b)} with an
 * <em>implicit cast</em> back to the type {@code T} of {@code a}. So {@code byte b += 300}
 * compiles without a word and wraps around, and {@code int total += 0.99} quietly drops the
 * fraction, while the plain {@code b = b + 300} is a compile error. Java 20's javac can flag
 * these spots:
 * <pre>
 *   javac -Xlint:lossy-conversions Totals.java
 *   warning: [lossy-conversions] implicit cast from int to byte in compound assignment is possibly lossy
 * </pre>
 * The lint is off by default and part of {@code -Xlint:all}. This class shows the run-time
 * effect; the integration test compiles {@code samples/lossy-conversions} with the flag and
 * checks the warnings. The methods below are annotated with
 * {@code @SuppressWarnings("lossy-conversions")}: that is how a deliberate narrowing is marked
 * (this module builds with {@code -Xlint:all}).
 *
 * @author Animesh Kumar Dubey
 */
public final class LossyConversions {

    private LossyConversions() {
    }

    /** {@code byte += int}: the int sum is cast back to byte and wraps around. */
    @SuppressWarnings("lossy-conversions")
    public static byte addToByte(byte start, int amount) {
        byte value = start;
        value += amount; // really: value = (byte) (value + amount)
        return value;
    }

    /** {@code int += double}: the double sum is cast back to int, dropping the fraction. */
    @SuppressWarnings("lossy-conversions")
    public static int sumPrices(double... prices) {
        int total = 0;
        for (double price : prices) {
            total += price; // really: total = (int) (total + price)
        }
        return total;
    }

    /** The honest version: keep the wide type until the end and round on purpose. */
    public static long sumPricesInCents(double... prices) {
        double total = 0;
        for (double price : prices) {
            total += price; // double += double: no narrowing
        }
        return Math.round(total * 100);
    }

    /** {@code short *= int} overflow: 300 * 300 = 90000 does not fit in a short. */
    @SuppressWarnings("lossy-conversions")
    public static short square(short value) {
        short result = value;
        result *= value; // really: result = (short) (result * value)
        return result;
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[TOOLING in Java 20] javac -Xlint:lossy-conversions (implicit narrowing in compound assignments)");
        out.println("byte 10 += 300      -> " + addToByte((byte) 10, 300) + " (310 wrapped around)");
        out.println("byte 10 += 100      -> " + addToByte((byte) 10, 100) + " (fits)");
        out.println("int 0 += 0.99 x3    -> " + sumPrices(0.99, 0.99, 0.99) + " (fractions dropped)");
        out.println("in cents, rounded   -> " + sumPricesInCents(0.99, 0.99, 0.99));
        out.println("short 300 *= 300    -> " + square((short) 300) + " (90000 overflowed)");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
