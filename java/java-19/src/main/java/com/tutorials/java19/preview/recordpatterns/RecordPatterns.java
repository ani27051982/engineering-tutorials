package com.tutorials.java19.preview.recordpatterns;

import java.io.PrintStream;
import java.util.List;

/**
 * JEP 405 (PREVIEW in Java 19, first preview): record patterns.
 *
 * <p>Java 16 gave us {@code o instanceof Point p} followed by {@code p.x()} and {@code p.y()}.
 * A <b>record pattern</b> takes the record apart in the test itself:
 * {@code o instanceof Point(int x, int y)} matches a {@code Point} and binds its components.
 * Patterns nest, so a whole data structure can be matched and destructured in one expression,
 * and {@code var} can be used for components. Record patterns work in {@code instanceof} and in
 * {@code switch} (together with the third preview of pattern matching for switch, JEP 427).
 *
 * <p>Java 19 specifics (changed later):
 * <ul>
 *   <li>a generic record must be matched with explicit type arguments, e.g.
 *       {@code Box<String>(var s)}; inference arrived in Java 20;</li>
 *   <li>a record pattern could be named ({@code case Point(var x, var y) p}); Java 20 removed
 *       this;</li>
 *   <li>{@code null} never matches a record pattern.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class RecordPatterns {

    /** A 2-D point. */
    public record Point(int x, int y) {
    }

    /** A colour for points. */
    public enum Color { RED, GREEN, BLUE }

    /** A point with a colour (a record that contains a record). */
    public record ColoredPoint(Point point, Color color) {
    }

    /** An axis-aligned rectangle given by two coloured corners. */
    public record Rectangle(ColoredPoint upperLeft, ColoredPoint lowerRight) {
    }

    /** A generic record, to show explicit type arguments in a pattern. */
    public record Box<T>(T content) {
    }

    private RecordPatterns() {
    }

    /** Sum of the coordinates if {@code o} is a Point, else 0: one record pattern. */
    public static int sumIfPoint(Object o) {
        if (o instanceof Point(int x, int y)) {
            return x + y;
        }
        return 0;
    }

    /** Colour of the upper-left corner, digging three levels deep in one pattern. */
    public static String upperLeftColor(Object o) {
        if (o instanceof Rectangle(ColoredPoint(Point(var x, var y), Color c), ColoredPoint lowerRight)) {
            return c + " at (" + x + "," + y + ")";
        }
        return "not a rectangle";
    }

    /** Area of a rectangle, from nested patterns (var for every leaf). */
    public static int area(Rectangle rectangle) {
        if (rectangle instanceof Rectangle(ColoredPoint(Point(var x1, var y1), var c1),
                ColoredPoint(Point(var x2, var y2), var c2))) {
            return Math.abs(x2 - x1) * Math.abs(y2 - y1);
        }
        throw new IllegalStateException("unreachable: a non-null Rectangle always matches");
    }

    /** Record patterns in a switch, with guards ({@code when}, JEP 427) on the bound values. */
    public static String quadrant(Object o) {
        return switch (o) {
            case Point(int x, int y) when x == 0 && y == 0 -> "origin";
            case Point(int x, int y) when x > 0 && y > 0 -> "first quadrant";
            case Point(int x, int y) when x < 0 && y > 0 -> "second quadrant";
            case Point(int x, int y) -> "elsewhere (" + x + "," + y + ")";
            case ColoredPoint(Point p, Color c) -> c + " " + quadrant(p);
            default -> "not a point";
        };
    }

    /** A generic record needs explicit type arguments in a Java 19 record pattern. */
    public static int lengthOfBoxedString(Box<String> box) {
        if (box instanceof Box<String>(var s) && s != null) {
            return s.length();
        }
        return -1;
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 19, JEP 405] record patterns");
        Rectangle r = new Rectangle(new ColoredPoint(new Point(1, 5), Color.RED),
                new ColoredPoint(new Point(4, 1), Color.BLUE));
        out.println("sumIfPoint(Point(3,4)) = " + sumIfPoint(new Point(3, 4)));
        out.println("sumIfPoint(\"text\") = " + sumIfPoint("text"));
        out.println("sumIfPoint(null) = " + sumIfPoint(null) + " (null never matches)");
        out.println("upperLeftColor(rectangle) = " + upperLeftColor(r));
        out.println("area(rectangle) = " + area(r));
        for (Object o : List.of(new Point(0, 0), new Point(2, 3), new Point(-2, 3), new Point(1, -1),
                new ColoredPoint(new Point(5, 5), Color.GREEN), "nope")) {
            out.println("quadrant(" + o + ") = " + quadrant(o));
        }
        out.println("lengthOfBoxedString(Box(\"record\")) = " + lengthOfBoxedString(new Box<>("record")));
        out.println("lengthOfBoxedString(Box(null)) = " + lengthOfBoxedString(new Box<>(null)));
    }

    /** Runs the demo on the console (needs --enable-preview on JDK 19). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
