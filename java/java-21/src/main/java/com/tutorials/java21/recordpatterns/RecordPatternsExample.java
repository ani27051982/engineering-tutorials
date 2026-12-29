package com.tutorials.java21.recordpatterns;

import java.io.PrintStream;
import java.util.List;

/**
 * Record patterns (JEP 440, standard in Java 21): take a record apart right inside
 * {@code instanceof} or a {@code case} label, including records nested in records.
 *
 * <p>Before Java 21 you tested the type, cast, then called each accessor:
 * <pre>{@code
 * if (obj instanceof Line l) { Point s = l.start(); int x = s.x(); ... }
 * }</pre>
 * A record pattern names the components directly: {@code obj instanceof Line(Point(var x, var y), Point end)}.
 * The compiler calls the accessors for you, binds the variables, and the match fails (instead of
 * throwing) if any nested part does not match, for example when a component is {@code null}.
 *
 * <p>Record patterns work wherever patterns work: {@code instanceof}, {@code switch} (see the
 * {@code switchpatterns} package) and, combined with generic records, type arguments are inferred.
 *
 * @author Animesh Kumar Dubey
 */
public final class RecordPatternsExample {

    private RecordPatternsExample() {
    }

    /** A 2D point; the smallest record to deconstruct. */
    public record Point(int x, int y) {
    }

    /** A line made of two points: nested records give nested patterns. */
    public record Line(Point start, Point end) {
    }

    /** A colour tag so the nesting can go one level deeper. */
    public enum Color { RED, GREEN, BLUE }

    /** A point with a colour: used to show a pattern three levels deep. */
    public record ColoredPoint(Point point, Color color) {
    }

    /** A rectangle given by two coloured corners. */
    public record Rectangle(ColoredPoint upperLeft, ColoredPoint lowerRight) {
    }

    /**
     * A generic record: the pattern {@code Box(var value)} infers {@code Box<T>}'s type argument.
     *
     * @param <T> type of the boxed value
     * @param value the boxed value (may be null)
     */
    public record Box<T>(T value) {
    }

    /**
     * Returns the Manhattan length of a line using a nested record pattern.
     *
     * @param obj any object; non-lines give -1
     * @return |x1-x2| + |y1-y2| for a {@link Line}, otherwise -1
     */
    public static int manhattanLength(Object obj) {
        // One instanceof does the type test, the null checks and binds four ints.
        if (obj instanceof Line(Point(var x1, var y1), Point(var x2, var y2))) {
            return Math.abs(x1 - x2) + Math.abs(y1 - y2);
        }
        return -1;
    }

    /**
     * Reports the colour of a rectangle's upper-left corner, three levels deep.
     *
     * @param obj any object
     * @return the colour name, or "not a rectangle"
     */
    public static String upperLeftColor(Object obj) {
        // Components we do not care about can be matched with a type pattern (or 'var').
        if (obj instanceof Rectangle(ColoredPoint(Point p, Color c), ColoredPoint lowerRight)) {
            return c + " at (" + p.x() + "," + p.y() + ")";
        }
        return "not a rectangle";
    }

    /**
     * Describes a {@link Box} with a switch over record patterns; the type argument of {@code Box}
     * is inferred, and nested type patterns pick the right branch.
     *
     * @param box a box holding anything
     * @return a description of the content
     */
    public static String describeBox(Box<?> box) {
        return switch (box) {
            // Nested type pattern: matches only when value is a String.
            case Box(String s) -> "box of text \"" + s + "\"";
            case Box(Integer i) when i > 100 -> "box of a big number " + i;
            case Box(Integer i) -> "box of a number " + i;
            // A type narrower than the component's never matches null, so null falls through to here:
            // 'var v' (like any total pattern on the component) does match null.
            case Box(var v) -> "box of " + (v == null ? "nothing" : v.getClass().getSimpleName());
        };
    }

    /**
     * Shows that a nested pattern simply fails (no NullPointerException) when a component is null.
     *
     * @return the length for a line whose start is null: -1
     */
    public static int lineWithNullStart() {
        return manhattanLength(new Line(null, new Point(1, 1)));
    }

    /**
     * Sums the x coordinates of every {@link Point} in a mixed list, using record patterns in a loop.
     *
     * @param items objects of any type
     * @return sum of x for points and of both x values for lines
     */
    public static int sumOfX(List<?> items) {
        int sum = 0;
        for (Object item : items) {
            // switch with record patterns; 'default' handles everything else.
            sum += switch (item) {
                case Point(var x, var y) -> x;
                case Line(Point(var x1, var y1), Point(var x2, var y2)) -> x1 + x2;
                default -> 0;
            };
        }
        return sum;
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Record patterns (standard in Java 21, JEP 440) ==");
        Line line = new Line(new Point(1, 2), new Point(4, 6));
        out.println("manhattanLength(" + line + ") = " + manhattanLength(line));
        out.println("manhattanLength(\"text\") = " + manhattanLength("text"));
        out.println("line with null start -> " + lineWithNullStart() + " (pattern fails, no NPE)");
        Rectangle rect = new Rectangle(
                new ColoredPoint(new Point(0, 10), Color.RED),
                new ColoredPoint(new Point(10, 0), Color.BLUE));
        out.println("upperLeftColor(rect) = " + upperLeftColor(rect));
        out.println(describeBox(new Box<>("hi")));
        out.println(describeBox(new Box<>(7)));
        out.println(describeBox(new Box<>(700)));
        out.println(describeBox(new Box<>(3.5)));
        out.println(describeBox(new Box<>(null)));
        out.println("sumOfX([Point(1,1), Line((2,0),(3,0)), \"x\"]) = "
                + sumOfX(List.of(new Point(1, 1), new Line(new Point(2, 0), new Point(3, 0)), "x")));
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
