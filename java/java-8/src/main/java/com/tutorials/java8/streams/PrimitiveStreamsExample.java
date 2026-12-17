package com.tutorials.java8.streams;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.IntSummaryStatistics;
import java.util.List;
import java.util.OptionalDouble;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

/**
 * Primitive streams (JEP 107, Standard in Java 8): {@link IntStream}, {@link LongStream} and
 * {@code DoubleStream}.
 *
 * <p>{@code Stream<Integer>} boxes every number into an {@code Integer} object, which costs
 * memory and time. The primitive streams hold raw {@code int}/{@code long}/{@code double} values
 * and add numeric terminal operations that {@code Stream<T>} does not have: {@code sum()},
 * {@code average()}, {@code min()}, {@code max()}, {@code summaryStatistics()}.
 *
 * <p>Conversions: {@code mapToInt} (object to int), {@code boxed()} / {@code mapToObj}
 * (int to object), {@code asLongStream()} / {@code asDoubleStream()} (widening).
 *
 * @author Animesh Kumar Dubey
 */
public final class PrimitiveStreamsExample {

    private PrimitiveStreamsExample() {
    }

    /**
     * range is half-open [start, end), rangeClosed includes the end.
     *
     * @param n the upper bound
     * @return "range=..., rangeClosed=..." for 1..n
     */
    public static String ranges(int n) {
        return "range(1," + n + ")=" + Arrays.toString(IntStream.range(1, n).toArray())
                + ", rangeClosed(1," + n + ")=" + Arrays.toString(IntStream.rangeClosed(1, n).toArray());
    }

    /**
     * Sums word lengths without boxing, using mapToInt.
     *
     * @param words the words
     * @return total number of characters
     */
    public static int totalLength(List<String> words) {
        return words.stream().mapToInt(String::length).sum();
    }

    /**
     * average() returns OptionalDouble because an empty stream has no average.
     *
     * @param values the values
     * @return the average, or empty for no values
     */
    public static OptionalDouble average(int... values) {
        return IntStream.of(values).average();
    }

    /**
     * One pass computes count, sum, min, average and max.
     *
     * @param values the values
     * @return the statistics object
     */
    public static IntSummaryStatistics stats(int... values) {
        return IntStream.of(values).summaryStatistics();
    }

    /**
     * Factorial with LongStream.rangeClosed and reduce; long avoids int overflow up to 20!.
     *
     * @param n a value from 0 to 20
     * @return n!
     */
    public static long factorial(int n) {
        if (n < 0 || n > 20) {
            throw new IllegalArgumentException("n must be in 0..20 to fit in a long, got " + n);
        }
        // reduce(1, ...) returns the identity 1 for n = 0, which is correct: 0! = 1.
        return LongStream.rangeClosed(1, n).reduce(1L, (a, b) -> a * b);
    }

    /**
     * mapToObj turns ints back into objects, here labels.
     *
     * @param count how many labels
     * @return "item-1", "item-2", ...
     */
    public static List<String> labels(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> "item-" + i).collect(Collectors.toList());
    }

    /**
     * String.chars() (new in Java 8) gives an IntStream of UTF-16 code units.
     *
     * @param text the text
     * @return number of vowels (a, e, i, o, u; case-insensitive)
     */
    public static long countVowels(String text) {
        return text.toLowerCase(java.util.Locale.ROOT).chars().filter(c -> "aeiou".indexOf(c) >= 0).count();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Primitive streams (JEP 107, Standard in Java 8) ==");
        out.println(ranges(5));
        out.println("total length of [java, streams]: " + totalLength(Arrays.asList("java", "streams")));
        out.println("average(2,4,9) = " + average(2, 4, 9).getAsDouble() + ", average() present? "
                + average().isPresent());
        IntSummaryStatistics st = stats(4, 8, 15, 16, 23, 42);
        // Print the fields ourselves: IntSummaryStatistics.toString formats the average with the
        // default locale, which would make the output differ between machines.
        out.println("summaryStatistics(4,8,15,16,23,42): count=" + st.getCount() + " sum=" + st.getSum()
                + " min=" + st.getMin() + " max=" + st.getMax() + " average=" + st.getAverage());
        out.println("factorial(20) = " + factorial(20));
        out.println("labels(3) = " + labels(3));
        out.println("vowels in \"Functional Programming\" = " + countVowels("Functional Programming"));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
