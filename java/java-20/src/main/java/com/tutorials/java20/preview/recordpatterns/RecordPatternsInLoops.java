package com.tutorials.java20.preview.recordpatterns;

import com.tutorials.java20.preview.recordpatterns.RecordPatterns.Pair;
import com.tutorials.java20.preview.recordpatterns.RecordPatterns.Point;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * JEP 432 (PREVIEW in Java 20 only): record patterns in the header of an enhanced {@code for}.
 *
 * <p>{@code for (Point(var x, var y) : points)} destructures every element as the loop runs.
 * The pattern must be exhaustive for the element type (a {@code List<Point>} with a
 * {@code Point(...)} pattern), and an element that is {@code null} makes the loop throw
 * {@link MatchException} (with a {@link NullPointerException} as its cause) instead of
 * silently skipping it.
 *
 * <p>This form existed only in Java 20: Java 21 removed it again (to be revisited later), which
 * is why it lives in its own class. Write {@code for (Point p : points)} plus a pattern in the
 * body on any other version.
 *
 * @author Animesh Kumar Dubey
 */
public final class RecordPatternsInLoops {

    private RecordPatternsInLoops() {
    }

    /** Sum of x*y over all points, destructuring each element in the loop header. */
    public static int sumOfProducts(List<Point> points) {
        int sum = 0;
        for (Point(var x, var y) : points) {
            sum += x * y;
        }
        return sum;
    }

    /** "first=second" for each pair; the generic Pair type arguments are inferred. */
    public static List<String> describePairs(List<Pair<String, Integer>> pairs) {
        List<String> lines = new ArrayList<>();
        for (Pair(var name, var count) : pairs) {
            lines.add(name + "=" + count);
        }
        return lines;
    }

    /** A null element cannot be destructured: the loop throws MatchException. */
    public static String loopOverNull() {
        List<Point> withNull = Arrays.asList(new Point(1, 1), null);
        try {
            int visited = 0;
            for (Point(var x, var y) : withNull) {
                visited++;
            }
            return "visited " + visited + " elements?!";
        } catch (MatchException e) {
            return "MatchException (cause " + e.getCause().getClass().getSimpleName() + ")";
        }
    }
}
