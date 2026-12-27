package com.tutorials.java20.preview.recordpatterns;

import java.io.PrintStream;
import java.util.List;

/**
 * JEP 432 (PREVIEW in Java 20, second preview): record patterns.
 *
 * <p>A record pattern {@code Point(int x, int y)} tests whether a value is a {@code Point} and,
 * if so, takes it apart into its components in one step. Patterns nest, so a whole tree of
 * records can be matched and destructured at once. What this second preview changed from
 * Java 19 (JEP 405):
 * <ul>
 *   <li><b>type-argument inference</b>: for a generic record, {@code Box(var s)} is enough;
 *       the compiler infers {@code Box<String>(var s)} from the type being matched (also for
 *       nested patterns);</li>
 *   <li><b>record patterns in enhanced {@code for}</b>: {@code for (Point(var x, var y) : points)}
 *       (shown in {@link RecordPatternsInLoops}; removed again in Java 21);</li>
 *   <li><b>named record patterns removed</b>: {@code Point(int x, int y) p} is no longer
 *       allowed.</li>
 * </ul>
 * Preview: compile and run with {@code --enable-preview} on JDK 20. Final in Java 21.
 *
 * @author Animesh Kumar Dubey
 */
public final class RecordPatterns {

    /** A 2-D point. */
    public record Point(int x, int y) {
    }

    /** A line between two points (a record of records). */
    public record Line(Point from, Point to) {
    }

    /** A generic container: shows type-argument inference in patterns. */
    public record Box<T>(T content) {
    }

    /** A generic pair, for nested generic patterns. */
    public record Pair<A, B>(A first, B second) {
    }

    private RecordPatterns() {
    }

    /** Manhattan length of a line, destructured with nested record patterns. */
    public static int manhattanLength(Object o) {
        if (o instanceof Line(Point(var x1, var y1), Point(var x2, var y2))) {
            return Math.abs(x2 - x1) + Math.abs(y2 - y1);
        }
        return -1;
    }

    /**
     * Type-argument inference (new in Java 20): {@code Box(var s)} on a {@code Box<String>}
     * is inferred as {@code Box<String>(var s)}, so {@code s} is a String without a cast.
     */
    public static String shout(Box<String> box) {
        if (box instanceof Box(var s) && s != null) {
            return s.toUpperCase(java.util.Locale.ROOT) + "!";
        }
        return "(empty box)";
    }

    /** Inference also works for nested generic patterns: Box(Pair(var name, var age)). */
    public static String person(Box<Pair<String, Integer>> box) {
        if (box instanceof Box(Pair(var name, var age))) {
            // name is a String and age an Integer, both inferred.
            return name + " is " + age;
        }
        return "no person";
    }

    /** Record patterns with guards in a switch, inference included. */
    public static String classify(Object o) {
        return switch (o) {
            case Line(Point(var x1, var y1), Point(var x2, var y2)) when x1 == x2 && y1 == y2 -> "a degenerate line";
            case Line(Point(var x1, var y1), Point(var x2, var y2)) when x1 == x2 -> "a vertical line";
            case Line(Point(var x1, var y1), Point(var x2, var y2)) when y1 == y2 -> "a horizontal line";
            case Line l -> "a slanted line";
            case Point(var x, var y) -> "a point at " + x + "," + y;
            // On JDK 21 these two read "case Box<?>(String s)" and "case Box<?>(var other)". javac
            // 20.0.2 crashes when two cases of a switch take the same generic record apart with
            // different component patterns, so here the case takes the whole box and tests its
            // content in the guard instead.
            case Box<?> box when box.content() instanceof String s -> "a box with the text " + s;
            case Box<?> box -> "a box with " + box.content();
            default -> "something else";
        };
    }

    /** Prints the walkthrough (including the enhanced-for part from RecordPatternsInLoops). */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 20, JEP 432 (2nd preview)] record patterns");
        Line diagonal = new Line(new Point(1, 1), new Point(4, 5));
        out.println("manhattanLength(" + diagonal + ") = " + manhattanLength(diagonal));
        out.println("manhattanLength(\"text\") = " + manhattanLength("text"));
        out.println("shout(Box(\"java\")) = " + shout(new Box<>("java")) + " (Box(var s) inferred as Box<String>)");
        out.println("shout(Box(null)) = " + shout(new Box<>(null)));
        out.println("person(Box(Pair(\"Ada\", 36))) = " + person(new Box<>(new Pair<>("Ada", 36))));
        for (Object o : List.of(new Line(new Point(2, 2), new Point(2, 2)), new Line(new Point(0, 0), new Point(0, 9)),
                new Line(new Point(0, 3), new Point(7, 3)), diagonal, new Point(5, 6), new Box<>("hi"), new Box<>(42), 3.5)) {
            out.println("classify(" + o + ") = " + classify(o));
        }
        List<Point> points = List.of(new Point(1, 2), new Point(3, 4), new Point(5, 6));
        out.println("for (Point(var x, var y) : points) sum of x*y = " + RecordPatternsInLoops.sumOfProducts(points));
        out.println("pairs = " + RecordPatternsInLoops.describePairs(List.of(new Pair<>("a", 1), new Pair<>("b", 2))));
        out.println("loop over a list containing null -> " + RecordPatternsInLoops.loopOverNull());
    }

    /** Runs the demo on the console (needs --enable-preview on JDK 20). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
