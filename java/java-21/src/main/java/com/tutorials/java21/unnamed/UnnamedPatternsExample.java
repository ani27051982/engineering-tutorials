package com.tutorials.java21.unnamed;

import java.io.PrintStream;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;

/**
 * Unnamed patterns and variables (JEP 443, <strong>PREVIEW in Java 21</strong>; standard in Java 22
 * as JEP 456): write {@code _} for a variable or pattern component you must declare but never use.
 *
 * <p>Code often has to name things it ignores: the exception in a {@code catch} that only logs a
 * fixed message, the loop variable of "do this n times", the components of a record pattern you do
 * not care about. Naming them invites "unused variable" warnings and makes readers wonder whether
 * the name matters. With {@code _}:
 * <ul>
 *   <li>unnamed variable: {@code catch (NumberFormatException _)}, {@code for (var _ : list)},
 *       {@code (k, _) -> k}, {@code try (var _ = lock())};</li>
 *   <li>unnamed pattern: {@code case Point(var x, _)} matches any second component, including null;</li>
 *   <li>several patterns in one case label: {@code case Circle _, Square _ ->} (allowed only because
 *       none of them binds a variable).</li>
 * </ul>
 * {@code _} can be used many times in the same scope and can never be read.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnnamedPatternsExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 21, JEP 443; standard in Java 22]";

    private UnnamedPatternsExample() {
    }

    /** A point; we often need only one of its coordinates. */
    public record Point(int x, int y) {
    }

    /** Shapes used to show multiple patterns in one case label. */
    public sealed interface Shape permits Circle, Square, Triangle {
    }

    /** A circle. */
    public record Circle(double r) implements Shape {
    }

    /** A square. */
    public record Square(double side) implements Shape {
    }

    /** A triangle. */
    public record Triangle(double a, double b, double c) implements Shape {
    }

    /**
     * Parses an int, ignoring the exception object.
     *
     * @param text any text
     * @param fallback value for unparsable input
     * @return the parsed value or the fallback
     */
    public static int parseOr(String text, int fallback) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException _) { // the exception itself is irrelevant here
            return fallback;
        }
    }

    /**
     * Counts elements without using the loop variable.
     *
     * @param items any iterable
     * @return the number of elements
     */
    public static int count(Iterable<?> items) {
        int n = 0;
        for (var _ : items) { // "for each element" without naming it
            n++;
        }
        return n;
    }

    /**
     * Returns the x coordinate of a point, ignoring y with an unnamed pattern.
     *
     * @param obj any object
     * @return x, or -1 for non-points
     */
    public static int xOf(Object obj) {
        if (obj instanceof Point(int x, _)) {
            return x;
        }
        return -1;
    }

    /**
     * Groups shapes into "round" and "angular" using several unnamed patterns in one case.
     *
     * @param shape a shape
     * @return "round" or "angular"
     */
    public static String kind(Shape shape) {
        return switch (shape) {
            case Circle _ -> "round";
            case Square _, Triangle _ -> "angular"; // two patterns, one branch, nothing bound
        };
    }

    /**
     * Takes elements off a queue in pairs, keeping only the first of each pair; the second is
     * removed but intentionally unused.
     *
     * @param values values to process
     * @return every other element
     */
    public static List<Integer> firstOfEachPair(List<Integer> values) {
        Queue<Integer> queue = new ArrayDeque<>(values);
        List<Integer> kept = new java.util.ArrayList<>();
        while (queue.size() >= 2) {
            var first = queue.remove();
            var _ = queue.remove(); // side effect wanted, value not
            kept.add(first);
        }
        return kept;
    }

    /**
     * Uses {@code _} as an unused lambda parameter.
     *
     * @param map a map
     * @return the keys joined in iteration order of a sorted copy
     */
    public static String keys(Map<String, Integer> map) {
        StringBuilder sb = new StringBuilder();
        new java.util.TreeMap<>(map).forEach((key, _) -> sb.append(key));
        return sb.toString();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Unnamed patterns and variables " + STATUS + " ==");
        out.println("parseOr(\"12\", 0) = " + parseOr("12", 0) + ", parseOr(\"x\", 0) = " + parseOr("x", 0));
        out.println("count([a, b, c]) = " + count(List.of("a", "b", "c")));
        out.println("xOf(Point(3, 4)) = " + xOf(new Point(3, 4)) + ", xOf(\"p\") = " + xOf("p"));
        out.println("kind(Circle) = " + kind(new Circle(1)) + ", kind(Square) = " + kind(new Square(1))
                + ", kind(Triangle) = " + kind(new Triangle(3, 4, 5)));
        out.println("firstOfEachPair([1..6]) = " + firstOfEachPair(List.of(1, 2, 3, 4, 5, 6)));
        out.println("keys({b=2, a=1}) = " + keys(Map.of("b", 2, "a", 1)));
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
