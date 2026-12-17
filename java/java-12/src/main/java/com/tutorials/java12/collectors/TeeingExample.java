package com.tutorials.java12.collectors;

import java.io.PrintStream;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * {@code Collectors.teeing} (Java 12): feed every element to TWO collectors and merge their results.
 *
 * <p>Like a T-shaped pipe fitting ("tee"), the stream is split in two:
 * {@code teeing(downstream1, downstream2, merger)}. Each downstream collector sees every element;
 * when the stream is done, {@code merger} combines both results into one value. This replaces the
 * old choice between streaming the data twice (impossible for a one-shot stream, wasteful for an
 * expensive one) and writing a custom collector.
 *
 * <p>Typical uses: average = sum / count, min and max in one pass, "matching and not matching"
 * lists with different collectors, a total plus a breakdown.
 *
 * <p>Status: Standard (new API in Java 12).
 *
 * @author Animesh Kumar Dubey
 */
public final class TeeingExample {

    private TeeingExample() {
    }

    /**
     * A result type for the min/max example (records only exist from Java 14 as a preview, so
     * this is a small final class).
     *
     * @author Animesh Kumar Dubey
     */
    public static final class Range {
        private final int min;
        private final int max;

        /** Creates a range; {@code min} must not be greater than {@code max}. */
        public Range(int min, int max) {
            if (min > max) {
                throw new IllegalArgumentException("min " + min + " > max " + max);
            }
            this.min = min;
            this.max = max;
        }

        /** Smallest value. */
        public int min() {
            return min;
        }

        /** Largest value. */
        public int max() {
            return max;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Range && ((Range) o).min == min && ((Range) o).max == max;
        }

        @Override
        public int hashCode() {
            return Objects.hash(min, max);
        }

        @Override
        public String toString() {
            return "Range[" + min + ".." + max + "]";
        }
    }

    /** Average computed in ONE pass: sum and count collected side by side, then divided. */
    public static double average(List<Integer> values) {
        return values.stream().collect(Collectors.teeing(
                Collectors.summingDouble(Integer::doubleValue), // downstream 1: sum
                Collectors.counting(),                          // downstream 2: count
                (sum, count) -> count == 0 ? 0.0 : sum / count)); // merger
    }

    /**
     * Minimum and maximum in one pass; empty when there are no values.
     *
     * <p>{@code minBy}/{@code maxBy} each produce an Optional; the merger combines them.
     */
    public static Optional<Range> range(Stream<Integer> values) {
        return values.collect(Collectors.teeing(
                Collectors.minBy(Comparator.<Integer>naturalOrder()),
                Collectors.maxBy(Comparator.<Integer>naturalOrder()),
                (min, max) -> min.isPresent() ? Optional.of(new Range(min.get(), max.get())) : Optional.empty()));
    }

    /**
     * "3 of 5 passed: [a, c, e]": a count of everything plus a filtered list, in one pass.
     *
     * <p>The stream runs over indexes; downstream 1 counts all of them, downstream 2 keeps the
     * names whose score reaches the pass mark.
     */
    public static String passReport(List<String> names, List<Integer> scores, int passMark) {
        if (names.size() != scores.size()) {
            throw new IllegalArgumentException("names and scores differ in length");
        }
        return Stream.iterate(0, i -> i < names.size(), i -> i + 1) // Java 9 iterate with a condition
                .collect(Collectors.teeing(
                        Collectors.counting(),
                        Collectors.filtering(i -> scores.get(i) >= passMark,
                                Collectors.mapping(names::get, Collectors.toList())),
                        (all, passed) -> passed.size() + " of " + all + " passed: " + passed));
    }

    /** Nested teeing: total, count and the joined names of orders above a threshold. */
    public static String orderSummary(List<Integer> amounts, int bigOrder) {
        return amounts.stream().collect(Collectors.teeing(
                Collectors.summingInt(Integer::intValue),
                Collectors.filtering(a -> a >= bigOrder, Collectors.mapping(String::valueOf, Collectors.joining(","))),
                (total, big) -> "total=" + total + " big=[" + big + "]"));
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 12] Collectors.teeing");
        out.println("average([2, 4, 9]) = " + average(List.of(2, 4, 9)));
        out.println("average([]) = " + average(List.of()));
        out.println("range(5, 1, 9, 3) = " + range(Stream.of(5, 1, 9, 3)).orElseThrow());
        out.println("range(empty) = " + range(Stream.empty()));
        out.println(passReport(List.of("a", "b", "c", "d", "e"), List.of(70, 40, 90, 10, 55), 50));
        out.println("orderSummary([10, 250, 40, 900], 100) = " + orderSummary(List.of(10, 250, 40, 900), 100));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
