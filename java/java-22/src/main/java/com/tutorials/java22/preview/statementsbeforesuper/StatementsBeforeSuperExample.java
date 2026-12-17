package com.tutorials.java22.preview.statementsbeforesuper;

import java.io.PrintStream;
import java.io.Serial;
import java.math.BigInteger;

/**
 * Statements before {@code super(...)} (JEP 447, <strong>PREVIEW in Java 22</strong>): a
 * constructor may run statements <em>before</em> its explicit {@code super(...)} or {@code this(...)}
 * call, as long as they do not touch the object under construction.
 *
 * <p>Until now the constructor call had to be the very first statement. To validate an argument
 * or compute a value for the superclass you needed awkward workarounds: a static helper method,
 * or validating <em>after</em> the superclass had already done expensive work with bad input.
 * JEP 447 allows a <em>prologue</em>:
 * <pre>{@code
 * PositiveBigInteger(long value) {
 *     if (value <= 0) throw new IllegalArgumentException(...);   // fail fast
 *     super(Long.toString(value));
 * }
 * }</pre>
 * Rule in Java 22: code before {@code super(...)} runs in a <em>pre-construction context</em>:
 * it may use parameters and locals and call static methods, but must not read or write fields of
 * {@code this}, call instance methods, or use {@code this}/{@code super} at all. (Java 23's second
 * preview, JEP 482, additionally allows <em>assigning</em> fields there; final in Java 25.)
 *
 * @author Animesh Kumar Dubey
 */
public final class StatementsBeforeSuperExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 22, JEP 447]";

    private StatementsBeforeSuperExample() {
    }

    /** A BigInteger that refuses zero and negative values before BigInteger parses anything. */
    public static final class PositiveBigInteger extends BigInteger {

        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * Validates first, then delegates.
         *
         * @param value a positive value
         * @throws IllegalArgumentException if value is not positive
         */
        public PositiveBigInteger(long value) {
            if (value <= 0) {                          // statement before super(...): new in 22 (preview)
                throw new IllegalArgumentException("not positive: " + value);
            }
            super(Long.toString(value));
        }
    }

    /** Base class that takes a name and an area. */
    public static class Shape {

        private final String name;
        private final long area;

        /**
         * Creates the shape.
         *
         * @param name its name
         * @param area its area
         */
        public Shape(String name, long area) {
            this.name = name;
            this.area = area;
        }

        /**
         * Describes the shape.
         *
         * @return "name area=N"
         */
        public String describe() {
            return name + " area=" + area;
        }
    }

    /** A square computes the superclass arguments in local variables first. */
    public static final class Square extends Shape {

        /**
         * Computes once, then passes both values up.
         *
         * @param side side length, must not be negative
         */
        public Square(int side) {
            if (side < 0) {
                throw new IllegalArgumentException("negative side");
            }
            long area = (long) side * side;            // a local: allowed before super(...)
            String name = "square(" + side + ")";
            super(name, area);
        }
    }

    /**
     * A record whose extra constructor parses text before delegating with {@code this(...)}.
     *
     * @param low lower bound
     * @param high upper bound
     */
    public record Range(int low, int high) {

        /** Canonical constructor validates the bounds. */
        public Range {
            if (low > high) {
                throw new IllegalArgumentException(low + " > " + high);
            }
        }

        /**
         * Parses "low-high". Before Java 22 the split had to be done twice (once per argument)
         * or hidden in a static helper; now it is a plain local variable.
         *
         * @param text e.g. "3-9"
         */
        public Range(String text) {
            String[] parts = text.split("-", 2);      // statement before this(...)
            if (parts.length != 2) {
                throw new IllegalArgumentException("expected low-high: " + text);
            }
            this(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()));
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Statements before super(...) " + STATUS + " ==");
        out.println("new PositiveBigInteger(42) = " + new PositiveBigInteger(42));
        try {
            new PositiveBigInteger(-1);
        } catch (IllegalArgumentException e) {
            out.println("new PositiveBigInteger(-1) -> " + e.getMessage() + " (rejected before BigInteger ran)");
        }
        out.println("new Square(3).describe() = " + new Square(3).describe());
        out.println("new Range(\"3-9\") = " + new Range("3-9"));
        try {
            new Range("9");
        } catch (IllegalArgumentException e) {
            out.println("new Range(\"9\") -> " + e.getMessage());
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
