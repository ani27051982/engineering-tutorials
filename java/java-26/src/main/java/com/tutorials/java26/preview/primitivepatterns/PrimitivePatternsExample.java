package com.tutorials.java26.preview.primitivepatterns;

import java.io.PrintStream;

/**
 * Primitive types in patterns, {@code instanceof} and {@code switch} (JEP 530, PREVIEW in Java 26,
 * fourth preview; first previewed in 23 as JEP 455, again in 24 as JEP 488 and in 25 as JEP 507).
 *
 * <p>Until now patterns worked only on reference types: {@code switch} could not take a
 * {@code long}, {@code double}, {@code float} or {@code boolean} selector, and there was no
 * safe way to ask "does this int fit in a byte?" without manual range checks. With this feature:
 * <ul>
 *   <li>{@code x instanceof byte b} is true only if the conversion from x's type to byte is
 *       <em>exact</em> (no information lost), and then binds b;</li>
 *   <li>{@code switch} accepts every primitive type, with constant labels ({@code case 1L},
 *       {@code case true}) and type patterns with guards ({@code case int i when i > 0});</li>
 *   <li>record patterns can use primitive types for components and convert exactly
 *       (a {@code double} component matched by {@code int n} only if it is a whole number).</li>
 * </ul>
 * [PREVIEW in Java 26, JEP 530]
 *
 * @author Animesh Kumar Dubey
 */
public final class PrimitivePatternsExample {

    private PrimitivePatternsExample() {
    }

    /** A JSON number is a double; patterns let us ask if it is really an int. */
    public record JsonNumber(double value) {
    }

    /**
     * Exactness test with instanceof: does the int fit in a byte?
     *
     * @param value any int
     * @return "byte 42" or "not a byte"
     */
    public static String asByte(int value) {
        if (value instanceof byte b) { // exact: -128..127 only
            return "byte " + b;
        }
        return "not a byte";
    }

    /**
     * Exactness for floating point: a double matches {@code int} only if it is a whole number in
     * int range (and not -0.0, NaN or infinite).
     *
     * @param value any double
     * @return "int n" or "not an int"
     */
    public static String asInt(double value) {
        return value instanceof int i ? "int " + i : "not an int";
    }

    /**
     * A switch on a long selector with constant labels and a guarded primitive type pattern.
     *
     * @param bytes a size in bytes
     * @return a human description
     */
    public static String describeSize(long bytes) {
        return switch (bytes) {
            case 0L -> "empty";
            case 1L -> "one byte";
            case long n when n < 1024 -> n + " bytes";
            case long n -> (n / 1024) + " KiB";
        };
    }

    /**
     * A switch on boolean: exhaustive with the two constants, no default needed.
     *
     * @param enabled flag
     * @return "on" or "off"
     */
    public static String onOff(boolean enabled) {
        return switch (enabled) {
            case true -> "on";
            case false -> "off";
        };
    }

    /**
     * Record pattern with a primitive pattern for the component: whole JSON numbers become ints.
     *
     * @param number the JSON number
     * @return "integer n" or "decimal d"
     */
    public static String jsonKind(JsonNumber number) {
        return switch (number) {
            case JsonNumber(int n) -> "integer " + n;
            case JsonNumber(double d) -> "decimal " + d;
        };
    }

    /**
     * Prints the walkthrough. [PREVIEW in Java 26, JEP 530]
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Primitive types in patterns [PREVIEW in Java 26, JEP 530] ==");
        out.println("42 instanceof byte   -> " + asByte(42));
        out.println("300 instanceof byte  -> " + asByte(300));
        out.println("3.0 instanceof int   -> " + asInt(3.0));
        out.println("3.5 instanceof int   -> " + asInt(3.5));
        out.println("1e10 instanceof int  -> " + asInt(1e10));
        out.println("switch (long): 0 -> " + describeSize(0) + ", 1 -> " + describeSize(1)
                + ", 500 -> " + describeSize(500) + ", 4096 -> " + describeSize(4096));
        out.println("switch (boolean): " + onOff(true) + "/" + onOff(false));
        out.println("JsonNumber(7.0) -> " + jsonKind(new JsonNumber(7.0)) + ", JsonNumber(7.25) -> " + jsonKind(new JsonNumber(7.25)));
    }

    /**
     * Runs the demo on the console (needs --enable-preview).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
