package com.tutorials.java24.preview.flexibleconstructors;

import java.io.PrintStream;

/**
 * Flexible constructor bodies (JEP 492, PREVIEW in Java 24, third preview; standard in Java 25 as
 * JEP 513): statements may
 * now appear <em>before</em> the explicit {@code super(...)} or {@code this(...)} call. That
 * "prologue" may validate arguments, compute values and assign the class's own fields, but it may
 * not read fields or call instance methods (the object is not initialised yet).
 *
 * <p>Problems it solves:
 * <ol>
 *   <li><b>Fail fast</b>: validate arguments before the superclass constructor does any work.
 *       Without this feature you had to call a static helper inside the {@code super(...)} argument.</li>
 *   <li><b>Prepare shared arguments</b>: compute one value and pass it twice to {@code super}
 *       without an auxiliary private constructor.</li>
 *   <li><b>Safer overriding</b>: assign subclass fields before {@code super()} so a superclass
 *       constructor that calls an overridable method sees initialised fields instead of 0/null.
 *       {@link LegacyCircle} vs {@link Circle} shows the difference.</li>
 * </ol>
 * Requires {@code --enable-preview} on JDK 24. [PREVIEW in Java 24, JEP 492]
 *
 * @author Animesh Kumar Dubey
 */
public final class FlexibleConstructorsExample {

    private FlexibleConstructorsExample() {
    }

    /** A closed interval of integers; the superclass for the validation examples. */
    public static class Range {
        private final int low;
        private final int high;

        /**
         * Creates the range.
         *
         * @param low lower bound (inclusive)
         * @param high upper bound (inclusive)
         */
        public Range(int low, int high) {
            this.low = low;
            this.high = high;
        }

        /**
         * Lower bound.
         *
         * @return the lower bound
         */
        public int low() {
            return low;
        }

        /**
         * Upper bound.
         *
         * @return the upper bound
         */
        public int high() {
            return high;
        }

        @Override
        public String toString() {
            return "[" + low + ".." + high + "]";
        }
    }

    /** A range of positive numbers: validates in the constructor prologue (point 1). */
    public static final class PositiveRange extends Range {

        /**
         * Creates the range, rejecting bad bounds before {@link Range}'s constructor runs.
         *
         * @param low lower bound, must be positive
         * @param high upper bound, must be at least {@code low}
         * @throws IllegalArgumentException if the bounds are not a positive, ordered pair
         */
        public PositiveRange(int low, int high) {
            // Prologue: plain statements before super(...). Only arguments and locals are used.
            if (low <= 0) {
                throw new IllegalArgumentException("low must be positive: " + low);
            }
            if (high < low) {
                throw new IllegalArgumentException("high < low: " + high + " < " + low);
            }
            super(low, high);
        }
    }

    /** A one-point range parsed from text: computes a shared super argument (point 2). */
    public static final class SinglePoint extends Range {

        /**
         * Parses the text once and passes the value as both bounds.
         *
         * @param text a number, surrounding blanks allowed
         * @throws NumberFormatException if the text is not an int
         */
        public SinglePoint(String text) {
            int value = Integer.parseInt(text.strip()); // a local in the prologue
            super(value, value);
        }
    }

    /** A shape whose constructor calls an overridable method (a classic trap). */
    public abstract static class Shape {
        private final String descriptionAtConstruction;

        /** Captures {@link #describe()} while the object is being built. */
        protected Shape() {
            // Calling an overridable method from a constructor runs the SUBCLASS override
            // before the subclass constructor body has finished.
            this.descriptionAtConstruction = describe();
        }

        /**
         * Describes the shape; overridden by subclasses.
         *
         * @return a description
         */
        protected abstract String describe();

        /**
         * What {@link #describe()} returned during construction.
         *
         * @return the captured description
         */
        public String descriptionAtConstruction() {
            return descriptionAtConstruction;
        }
    }

    /** Old style: field assigned after super(), so Shape's constructor sees radius == 0.0. */
    public static final class LegacyCircle extends Shape {
        private final double radius;

        /**
         * Creates the circle the pre-Java-25 way.
         *
         * @param radius the radius
         */
        public LegacyCircle(double radius) {
            super();              // Shape() calls describe() now, radius is still 0.0
            this.radius = radius;
        }

        @Override
        protected String describe() {
            return "circle r=" + radius;
        }
    }

    /** New style: field assigned in the prologue, so Shape's constructor sees the real radius. */
    public static final class Circle extends Shape {
        private final double radius;

        /**
         * Creates the circle, assigning the field before the superclass constructor runs.
         *
         * @param radius the radius, must be positive
         * @throws IllegalArgumentException if radius is not positive
         */
        public Circle(double radius) {
            if (radius <= 0) {
                throw new IllegalArgumentException("radius must be positive: " + radius);
            }
            this.radius = radius; // allowed in the prologue: assigning (not reading) own field
            super();
        }

        @Override
        protected String describe() {
            return "circle r=" + radius;
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Flexible constructor bodies [PREVIEW in Java 24, JEP 492] ==");
        out.println("new PositiveRange(1, 5) = " + new PositiveRange(1, 5));
        try {
            new PositiveRange(0, 5);
        } catch (IllegalArgumentException e) {
            out.println("new PositiveRange(0, 5) -> IllegalArgumentException: " + e.getMessage());
        }
        out.println("new SinglePoint(\" 7 \") = " + new SinglePoint(" 7 "));
        out.println("LegacyCircle(2.5) seen by Shape(): " + new LegacyCircle(2.5).descriptionAtConstruction());
        out.println("Circle(2.5) seen by Shape():       " + new Circle(2.5).descriptionAtConstruction());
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
