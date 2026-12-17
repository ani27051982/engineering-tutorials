package com.tutorials.java21.switchpatterns;

import java.io.PrintStream;
import java.util.Locale;

/**
 * Pattern matching for switch (JEP 441, standard in Java 21): {@code case} labels can be type
 * patterns and record patterns, refined with {@code when} guards, and can handle {@code null}.
 *
 * <p>The problem it solves: chains of {@code if (x instanceof A a) ... else if (x instanceof B b)}
 * are long, easy to get wrong, and the compiler cannot tell you when you forgot a case. A pattern
 * switch is an expression, and over a {@code sealed} hierarchy it is checked for
 * <em>exhaustiveness</em>: add a new permitted subtype and every switch that misses it stops compiling.
 *
 * <p>Rules shown here:
 * <ul>
 *   <li>{@code case Circle c} - type pattern, binds {@code c};</li>
 *   <li>{@code case Rectangle r when r.width() == r.height()} - a guard refines a pattern;
 *       guarded cases must come before the unguarded case they would otherwise be dominated by;</li>
 *   <li>{@code case null} - without it a {@code null} selector still throws {@link NullPointerException};</li>
 *   <li>{@code case null, default} - one branch for both;</li>
 *   <li>qualified enum constants ({@code case Direction.NORTH}) when the selector type is a sealed
 *       interface that enums implement;</li>
 *   <li>no {@code default} needed when the sealed hierarchy is fully covered.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class SwitchPatternsExample {

    private SwitchPatternsExample() {
    }

    /** A sealed shape hierarchy: the compiler knows every subtype, so switches can be exhaustive. */
    public sealed interface Shape permits Circle, Rectangle, Triangle {
    }

    /** A circle with a radius. */
    public record Circle(double radius) implements Shape {
    }

    /** An axis-aligned rectangle. */
    public record Rectangle(double width, double height) implements Shape {
    }

    /** A triangle given by base and height. */
    public record Triangle(double base, double height) implements Shape {
    }

    /**
     * Area of any shape. No {@code default}: the switch covers all permitted subtypes, so the
     * compiler accepts it as exhaustive (and would reject it if a new subtype were added).
     *
     * @param shape a non-null shape
     * @return its area
     */
    public static double area(Shape shape) {
        return switch (shape) {
            case Circle c -> Math.PI * c.radius() * c.radius();
            // Record patterns work in case labels too (see the recordpatterns package).
            case Rectangle(double w, double h) -> w * h;
            case Triangle t -> 0.5 * t.base() * t.height();
        };
    }

    /**
     * Classifies a shape with guards.
     *
     * @param shape a shape (null allowed)
     * @return a short label
     */
    public static String classify(Shape shape) {
        return switch (shape) {
            // case null makes the switch null-friendly; without it, a null shape throws NPE.
            case null -> "no shape";
            // Guarded case first: a guard narrows the pattern with any boolean expression.
            case Rectangle r when r.width() == r.height() -> "square " + r.width();
            case Rectangle r -> "rectangle " + r.width() + "x" + r.height();
            case Circle c when c.radius() == 0 -> "degenerate circle";
            case Circle c -> "circle r=" + c.radius();
            case Triangle t -> "triangle";
        };
    }

    /**
     * Pattern switch over {@code Object}: here a {@code default} is required, because
     * {@code Object} has unlimited subtypes.
     *
     * @param value anything
     * @return a description of what was matched
     */
    public static String describe(Object value) {
        return switch (value) {
            case Integer i when i < 0 -> "negative int " + i;
            case Integer i -> "int " + i;
            case Long l -> "long " + l;
            case String s when s.isBlank() -> "blank string";
            case String s -> "string of length " + s.length();
            case int[] array -> "int array of length " + array.length;
            // One branch for null and everything else.
            case null, default -> "something else: " + value;
        };
    }

    /** A sealed interface implemented by two enums: lets one switch mix constants of both. */
    public sealed interface Direction permits Compass, Vertical {
    }

    /** Horizontal directions. */
    public enum Compass implements Direction { NORTH, SOUTH, EAST, WEST }

    /** Vertical directions. */
    public enum Vertical implements Direction { UP, DOWN }

    /**
     * Uses qualified enum constants in case labels (new in Java 21): the selector type is the sealed
     * interface, so the constants must be written with their enum type.
     *
     * @param direction a direction
     * @return the axis it moves along
     */
    public static String axis(Direction direction) {
        return switch (direction) {
            case Compass.NORTH, Compass.SOUTH -> "north-south";
            case Compass.EAST, Compass.WEST -> "east-west";
            case Vertical.UP, Vertical.DOWN -> "vertical";
            // Exhaustive without default: every constant of every permitted enum is listed.
        };
    }

    /**
     * Shows that a pattern switch without {@code case null} throws {@link NullPointerException}
     * for a null selector, exactly like the old switch.
     *
     * @param shape possibly null
     * @return area if non-null
     */
    public static double areaWithoutNullCase(Shape shape) {
        return area(shape);
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Pattern matching for switch (standard in Java 21, JEP 441) ==");
        // Locale.ROOT: the decimal separator must not depend on the machine's language settings.
        out.printf(Locale.ROOT, "area(Circle(1)) = %.4f%n", area(new Circle(1)));
        out.printf(Locale.ROOT, "area(Rectangle(2,3)) = %.1f%n", area(new Rectangle(2, 3)));
        out.printf(Locale.ROOT, "area(Triangle(4,5)) = %.1f%n", area(new Triangle(4, 5)));
        out.println("classify(null) = " + classify(null));
        out.println("classify(Rectangle(2,2)) = " + classify(new Rectangle(2, 2)));
        out.println("classify(Rectangle(2,3)) = " + classify(new Rectangle(2, 3)));
        out.println("classify(Circle(0)) = " + classify(new Circle(0)));
        out.println("describe(-5) = " + describe(-5));
        out.println("describe(5L) = " + describe(5L));
        out.println("describe(\"  \") = " + describe("  "));
        out.println("describe(\"java\") = " + describe("java"));
        out.println("describe(new int[3]) = " + describe(new int[3]));
        out.println("describe(null) = " + describe(null));
        out.println("axis(Compass.EAST) = " + axis(Compass.EAST));
        out.println("axis(Vertical.UP) = " + axis(Vertical.UP));
        try {
            areaWithoutNullCase(null);
        } catch (NullPointerException e) {
            out.println("switch without case null on null -> NullPointerException");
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
