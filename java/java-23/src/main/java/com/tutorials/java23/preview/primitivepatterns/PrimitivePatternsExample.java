package com.tutorials.java23.preview.primitivepatterns;

import java.io.PrintStream;
import java.util.List;

/**
 * Primitive types in patterns, {@code instanceof} and {@code switch} (JEP 455,
 * <strong>PREVIEW in Java 23</strong>, first preview; still preview in 24 and 25).
 *
 * <p>Until Java 22, pattern matching worked only on reference types: {@code switch} could not
 * switch on a {@code long}, {@code float}, {@code double} or {@code boolean}, and there was no
 * pattern that asked "does this {@code int} fit in a {@code byte}?". Code fell back to manual
 * range checks and casts, and a careless cast silently loses information
 * ({@code (byte) 200 == -56}, {@code (int) 3.7 == 3}). JEP 455 makes primitive types first-class
 * in pattern matching:
 * <ul>
 *   <li>{@code value instanceof byte b} is true only when the conversion is <em>exact</em>, i.e.
 *       converting back gives the same value. No silent truncation or rounding;</li>
 *   <li>{@code switch} accepts {@code long}, {@code float}, {@code double} and {@code boolean}
 *       selectors, with constant labels and primitive type patterns (plus {@code when} guards);</li>
 *   <li>record patterns can use a narrower primitive for a component, e.g. {@code Reading(int i)}
 *       matches a {@code Reading(double)} whose value is a whole number.</li>
 * </ul>
 *
 * <p>When to use it: parsing numbers from JSON (always {@code double}) into the narrowest exact
 * type, range checks before narrowing, switching on a {@code long} id or a {@code boolean} flag.
 * Common mistake: expecting {@code 16_777_217 instanceof float} to be true; a {@code float} has only
 * 24 bits of precision, so that conversion is not exact and the test is false.
 *
 * @author Animesh Kumar Dubey
 */
public final class PrimitivePatternsExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 23, JEP 455]";

    private PrimitivePatternsExample() {
    }

    /**
     * Finds the narrowest integral type that holds {@code value} exactly.
     *
     * @param value any int
     * @return e.g. "byte 100", "short 1000" or "int 100000"
     */
    public static String narrowest(int value) {
        // Each instanceof is a safety check AND a conversion: it matches only if no information
        // is lost, and then binds the converted value. No manual range check, no cast.
        if (value instanceof byte b) {
            return "byte " + b;
        }
        if (value instanceof short s) {
            return "short " + s;
        }
        return "int " + value;
    }

    /**
     * Tests whether an {@code int} survives a round trip through {@code float}.
     *
     * @param value any int
     * @return true when the int is exactly representable as a float
     */
    public static boolean fitsInFloat(int value) {
        // float has a 24-bit significand: every int up to 2^24 fits, 2^24 + 1 does not.
        return value instanceof float;
    }

    /**
     * Converts a JSON-style {@code double} to an {@code int} only when nothing is lost.
     *
     * @param value a double, e.g. parsed from JSON
     * @return "int 42" for 42.0, otherwise "not an exact int: 42.5"
     */
    public static String exactInt(double value) {
        // 42.0 -> 42 matches; 42.5, NaN, infinities and values beyond int range do not.
        if (value instanceof int i) {
            return "int " + i;
        }
        return "not an exact int: " + value;
    }

    /**
     * Switches directly on a {@code long}: before Java 23 this did not compile.
     *
     * @param id a long id
     * @return a category
     */
    public static String classifyId(long id) {
        return switch (id) {
            case 0L -> "zero (reserved)";                  // long constant labels are allowed now
            case 1L, 2L -> "system id " + id;
            case long x when x < 0 -> "invalid (negative)"; // a guarded primitive type pattern
            case long x -> "user id " + x;                 // unconditional: makes the switch exhaustive
        };
    }

    /**
     * Switches on a {@code boolean}; {@code case true} and {@code case false} together are exhaustive,
     * so no {@code default} is needed.
     *
     * @param enabled a flag
     * @return "on" or "off"
     */
    public static String onOff(boolean enabled) {
        return switch (enabled) {
            case true -> "on";
            case false -> "off";
        };
    }

    /**
     * Switches on a {@code double} with guarded type patterns, e.g. to grade a temperature.
     *
     * @param celsius temperature
     * @return a description
     */
    public static String temperature(double celsius) {
        return switch (celsius) {
            case double d when Double.isNaN(d) -> "no reading";
            case double d when d < 0 -> "freezing";
            case double d when d < 25 -> "mild";
            case double d -> "hot";                        // total pattern, catches everything else
        };
    }

    /**
     * A sensor reading: JSON numbers arrive as {@code double}.
     *
     * @param value the measured value
     */
    public record Reading(double value) {
    }

    /**
     * Record pattern with a primitive pattern nested inside: {@code Reading(int whole)} matches when
     * the {@code double} component converts exactly to an {@code int}.
     *
     * @param reading a reading
     * @return "whole 20" or "fraction 20.5"
     */
    public static String describe(Reading reading) {
        return switch (reading) {
            case Reading(int whole) -> "whole " + whole;
            case Reading(double d) -> "fraction " + d;     // total for the component: exhaustive
        };
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Primitive types in patterns, instanceof and switch " + STATUS + " ==");
        for (int value : List.of(100, 1000, 100_000, -129)) {
            out.println("narrowest(" + value + ") = " + narrowest(value));
        }
        out.println("16777216 instanceof float = " + fitsInFloat(16_777_216));
        out.println("16777217 instanceof float = " + fitsInFloat(16_777_217) + " (needs 25 bits)");
        out.println("exactInt(42.0) = " + exactInt(42.0));
        out.println("exactInt(42.5) = " + exactInt(42.5));
        out.println("exactInt(3.0e10) = " + exactInt(3.0e10));
        for (long id : List.of(0L, 2L, -5L, 9_000_000_000L)) {
            out.println("classifyId(" + id + ") = " + classifyId(id));
        }
        out.println("onOff(true) = " + onOff(true) + ", onOff(false) = " + onOff(false));
        for (double t : List.of(-3.5, 18.0, 31.2, Double.NaN)) {
            out.println("temperature(" + t + ") = " + temperature(t));
        }
        out.println("describe(Reading(20.0)) = " + describe(new Reading(20.0)));
        out.println("describe(Reading(20.5)) = " + describe(new Reading(20.5)));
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
