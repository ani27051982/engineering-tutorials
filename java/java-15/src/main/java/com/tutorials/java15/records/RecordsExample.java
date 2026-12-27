package com.tutorials.java15.records;

import java.io.PrintStream;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Records (JEP 384, PREVIEW in Java 15, second preview).
 *
 * <p>A record is a class whose whole purpose is to carry data: {@code record Point(int x, int y)}
 * declares the private final fields, the canonical constructor, the accessors {@code x()} and
 * {@code y()}, and value-based {@code equals}, {@code hashCode} and {@code toString}. It removes the
 * boilerplate of "data classes" and, more importantly, states the intent: the state is exactly the
 * components, nothing hidden.
 *
 * <p>What the second preview (Java 15) changed over the first (Java 14): local enums and local
 * interfaces are allowed too (local records already were); a compact constructor may not assign
 * the fields any more (they are assigned automatically at its end); and the canonical constructor
 * no longer has to be public. Records became standard in Java 16 (JEP 395),
 * which also allowed static members in inner classes.
 *
 * <p><b>PREVIEW in Java 15:</b> compile and run with {@code --enable-preview} on JDK 15 exactly.
 * The reflection methods {@code Class.isRecord()} and {@code Class.getRecordComponents()} are
 * preview APIs in Java 15 as well.
 *
 * @author Animesh Kumar Dubey
 */
public final class RecordsExample {

    private RecordsExample() {
    }

    /**
     * The smallest record: two components, everything else generated.
     *
     * @param x horizontal coordinate
     * @param y vertical coordinate
     */
    public record Point(int x, int y) {
        /** A static field is allowed (instance fields are not: the components are the state). */
        public static final Point ORIGIN = new Point(0, 0);

        /**
         * Static factory methods are allowed and common.
         *
         * @param value both coordinates
         * @return a point on the diagonal
         */
        public static Point diagonal(int value) {
            return new Point(value, value);
        }

        /**
         * Ordinary instance methods are allowed too.
         *
         * @param other another point
         * @return the Manhattan distance
         */
        public int distanceTo(Point other) {
            return Math.abs(x - other.x) + Math.abs(y - other.y);
        }
    }

    /**
     * A compact constructor validates the arguments. It has no parameter list: the parameters
     * are the components, and the fields are assigned automatically after the body runs.
     *
     * @param low  lower bound (inclusive)
     * @param high upper bound (inclusive)
     */
    public record Range(int low, int high) {
        /** Validates the invariant {@code low <= high}. */
        public Range {
            if (low > high) {
                throw new IllegalArgumentException("low (" + low + ") must not exceed high (" + high + ")");
            }
        }

        /**
         * Length of the range.
         *
         * @return number of integers in the range
         */
        public int length() {
            return high - low + 1;
        }
    }

    /**
     * A compact constructor may also NORMALISE the parameters before they become fields.
     *
     * @param amount   amount in minor units (cents)
     * @param currency ISO currency code, stored in upper case
     */
    public record Money(long amount, String currency) implements Comparable<Money> {
        /** Rejects null and upper-cases the currency code. */
        public Money {
            Objects.requireNonNull(currency, "currency");
            // Assigning the PARAMETER is allowed and changes what is stored; assigning
            // this.currency here is a compile error since the second preview.
            currency = currency.toUpperCase(Locale.ROOT);
        }

        /**
         * Records can implement interfaces; here: order by currency, then amount.
         *
         * @param other the other amount
         * @return comparison result
         */
        @Override
        public int compareTo(Money other) {
            return Comparator.comparing(Money::currency).thenComparingLong(Money::amount).compare(this, other);
        }
    }

    /**
     * An explicit accessor can replace a generated one, for example to return a defensive copy.
     * Without it, a record holding an array would leak its internal array.
     *
     * @param name   label
     * @param scores scores, copied in and out
     */
    public record Scores(String name, int[] scores) {
        /** Copies the array so later changes by the caller cannot reach the record. */
        public Scores {
            scores = scores.clone();
        }

        /**
         * Returns a copy of the scores.
         *
         * @return a fresh copy of the array
         */
        @Override
        public int[] scores() {
            return scores.clone();
        }
    }

    /**
     * Uses a LOCAL record (allowed since the first preview) to hold an intermediate result inside one
     * method, instead of a {@code Map.Entry} or a throw-away class.
     *
     * @param words some words
     * @return the words sorted by length (longest first), then alphabetically, as "word:length"
     */
    public static List<String> longestWords(List<String> words) {
        // A local record is implicitly static: it cannot capture local variables of the method.
        record WordLength(String word, int length) {
        }
        return words.stream()
                .map(w -> new WordLength(w, w.length()))
                .sorted(Comparator.comparingInt(WordLength::length).reversed()
                        .thenComparing(WordLength::word))
                .map(wl -> wl.word() + ":" + wl.length())
                .collect(Collectors.toList());
    }

    /**
     * Lists the component names of any record class via reflection.
     *
     * @param type a record class
     * @return component names in declaration order
     * @throws IllegalArgumentException if {@code type} is not a record
     */
    public static List<String> componentNames(Class<?> type) {
        if (!type.isRecord()) {
            throw new IllegalArgumentException(type.getSimpleName() + " is not a record");
        }
        List<String> names = new ArrayList<>();
        for (RecordComponent component : type.getRecordComponents()) {
            names.add(component.getName() + ":" + component.getType().getSimpleName());
        }
        return names;
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Records [PREVIEW in Java 15, JEP 384, second preview] ==");
        Point p = new Point(3, 4);
        out.println("new Point(3, 4)            -> " + p);
        out.println("p.x() + p.y()              -> " + (p.x() + p.y()));
        out.println("p.equals(new Point(3, 4))  -> " + p.equals(new Point(3, 4)));
        out.println("hashCode equal too         -> " + (p.hashCode() == new Point(3, 4).hashCode()));
        out.println("Point.ORIGIN.distanceTo(p) -> " + Point.ORIGIN.distanceTo(p));
        out.println("Point.diagonal(7)          -> " + Point.diagonal(7));
        out.println("new Range(1, 10).length()  -> " + new Range(1, 10).length());
        try {
            new Range(5, 1);
        } catch (IllegalArgumentException e) {
            out.println("new Range(5, 1)            -> IllegalArgumentException: " + e.getMessage());
        }
        out.println("new Money(250, \"eur\")      -> " + new Money(250, "eur"));
        List<Money> wallet = new ArrayList<>(List.of(new Money(5, "usd"), new Money(1, "eur"), new Money(2, "usd")));
        wallet.sort(null); // natural order from compareTo
        out.println("sorted wallet              -> " + wallet);
        int[] raw = {1, 2, 3};
        Scores scores = new Scores("ana", raw);
        raw[0] = 99; // does not affect the record thanks to the copy in the compact constructor
        out.println("Scores after caller change -> " + Arrays.toString(scores.scores()));
        // equals on array components compares REFERENCES, a classic trap:
        out.println("equal Scores with arrays?  -> " + new Scores("a", new int[]{1}).equals(new Scores("a", new int[]{1})));
        out.println("longestWords               -> " + longestWords(List.of("record", "java", "preview", "class")));
        out.println("Point components           -> " + componentNames(Point.class));
        out.println("Money components           -> " + componentNames(Money.class));
        out.println("Point is a java.lang.Record -> " + (p instanceof Record));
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
