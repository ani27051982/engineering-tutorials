package com.tutorials.java20.halfprecision;

import java.io.PrintStream;

/**
 * New in Java 20 (Standard, API): conversions between {@code float} and IEEE 754
 * half-precision ("binary16", FP16) bit patterns.
 *
 * <p>Half-precision numbers take 16 bits: 1 sign bit, 5 exponent bits and 10 fraction bits
 * (11 significant bits with the hidden one). Machine-learning models, GPUs and image formats
 * store huge arrays of them to halve memory and bandwidth. Java has no {@code half} type, so
 * the values travel as {@code short} bit patterns, and before Java 20 every project wrote its
 * own (often subtly wrong) conversion. Java 20 adds:
 * <ul>
 *   <li>{@link Float#floatToFloat16(float)}: round a float to the nearest FP16 value
 *       (round-half-to-even) and return its 16 bits as a {@code short};</li>
 *   <li>{@link Float#float16ToFloat(short)}: widen FP16 bits to a float (exact).</li>
 * </ul>
 * HotSpot turns both into single CPU instructions where the hardware has them.
 * FP16 range: largest finite value 65504, smallest normal 2^-14, about 3 decimal digits.
 *
 * @author Animesh Kumar Dubey
 */
public final class HalfPrecision {

    /** Largest finite half-precision value. */
    public static final float MAX_HALF = 65504f;

    private HalfPrecision() {
    }

    /** float -&gt; FP16 bits -&gt; float: the value a float becomes when stored as FP16. */
    public static float roundTrip(float value) {
        return Float.float16ToFloat(Float.floatToFloat16(value));
    }

    /** The 16 bits of the FP16 encoding as 4 hex digits, e.g. {@code 3c00} for 1.0. */
    public static String bits(float value) {
        // A short is signed; mask to 16 bits so negative patterns print as 4 hex digits.
        return String.format(java.util.Locale.ROOT, "%04x", Float.floatToFloat16(value) & 0xFFFF);
    }

    /** Packs an array of floats as FP16, two bytes per value instead of four. */
    public static short[] pack(float[] values) {
        short[] packed = new short[values.length];
        for (int i = 0; i < values.length; i++) {
            packed[i] = Float.floatToFloat16(values[i]);
        }
        return packed;
    }

    /** Unpacks FP16 bit patterns back to floats. */
    public static float[] unpack(short[] packed) {
        float[] values = new float[packed.length];
        for (int i = 0; i < packed.length; i++) {
            values[i] = Float.float16ToFloat(packed[i]);
        }
        return values;
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 20, API] Float.floatToFloat16 / Float.float16ToFloat (IEEE 754 binary16)");
        for (float value : new float[] {1.0f, -2.0f, 0.5f, MAX_HALF, 0.1f, 3.14159f}) {
            out.println(value + " -> bits " + bits(value) + " -> back " + roundTrip(value));
        }
        out.println("70000 overflows to " + roundTrip(70000f));
        out.println("1e-8 underflows to " + roundTrip(1e-8f));
        out.println("NaN stays NaN: " + Float.isNaN(roundTrip(Float.NaN)));
        out.println("-0.0 keeps its sign: bits " + bits(-0.0f));
        out.println("2049 rounds to even -> " + roundTrip(2049f) + ", 2051 -> " + roundTrip(2051f));
        float[] weights = {0.25f, -1.5f, 100f};
        short[] packed = pack(weights);
        out.println("packed 3 weights into " + packed.length * Short.BYTES + " bytes instead of "
                + weights.length * Float.BYTES + "; unpacked = " + java.util.Arrays.toString(unpack(packed)));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
