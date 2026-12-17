package com.tutorials.java16.streams;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Stream additions in Java 16 (STANDARD): {@link Stream#toList()} and the {@code mapMulti} family.
 *
 * <ul>
 *   <li>{@code stream.toList()} is the short form of collecting to a list. The list is
 *       <b>unmodifiable</b> (like {@code Collectors.toUnmodifiableList()}) but, unlike that
 *       collector, it <b>accepts null elements</b>. {@code collect(Collectors.toList())} still
 *       returns a modifiable ArrayList (not guaranteed by its spec, but so in practice).</li>
 *   <li>{@code mapMulti(BiConsumer<T, Consumer<R>>)} replaces each element with zero or more
 *       elements by calling the given consumer ("push" style). It is an alternative to
 *       {@code flatMap} that avoids creating a small Stream per element and is handy when the
 *       number of results is small or computed imperatively. {@code mapMultiToInt/Long/Double}
 *       and {@code IntStream.mapMulti} etc. avoid boxing.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class StreamsExample {

    private StreamsExample() {
    }

    /**
     * Upper-cases words with the new terminal operation.
     *
     * @param words words
     * @return an unmodifiable list
     */
    public static List<String> upperCase(List<String> words) {
        return words.stream().map(String::toUpperCase).toList();
    }

    /**
     * Shows that {@code toList()} keeps null elements.
     *
     * @return {@code [a, null, b]}
     */
    public static List<String> withNulls() {
        return Stream.of("a", null, "b").toList();
    }

    /**
     * Flattens nested lists of any depth with a recursive {@code mapMulti}.
     *
     * @param nested a list whose elements are Integers or lists of the same kind
     * @return all integers in encounter order
     */
    public static List<Integer> flatten(List<?> nested) {
        return nested.stream().<Integer>mapMulti(StreamsExample::expand).toList();
    }

    /** Pushes every Integer found in {@code element} (recursively) to the downstream consumer. */
    private static void expand(Object element, java.util.function.Consumer<Integer> downstream) {
        if (element instanceof Iterable<?> iterable) {
            for (Object child : iterable) {
                expand(child, downstream);
            }
        } else if (element instanceof Integer i) {
            downstream.accept(i);
        }
        // anything else is dropped: mapMulti may emit zero elements
    }

    /**
     * Expands "item x quantity" orders into one entry per unit.
     *
     * @param orders strings like {@code "pen:2"}
     * @return {@code [pen, pen, ...]}
     */
    public static List<String> explodeOrders(List<String> orders) {
        return orders.stream()
                .<String>mapMulti((order, downstream) -> {
                    String[] parts = order.split(":");
                    int quantity = Integer.parseInt(parts[1]);
                    for (int i = 0; i < quantity; i++) {
                        downstream.accept(parts[0]);
                    }
                })
                .toList();
    }

    /**
     * Sums the digits of several numbers without boxing, using {@code mapMultiToInt}.
     *
     * @param numbers non-negative numbers as strings
     * @return the sum of all digits
     */
    public static int digitSum(List<String> numbers) {
        return numbers.stream()
                .mapMultiToInt((text, downstream) -> text.chars().map(c -> c - '0').forEach(downstream))
                .sum();
    }

    /**
     * Emits every number together with its negation, with the primitive {@code IntStream.mapMulti}.
     *
     * @param n upper bound (inclusive), starting from 1
     * @return e.g. for 2: {@code [1, -1, 2, -2]}
     */
    public static int[] plusMinus(int n) {
        return IntStream.rangeClosed(1, n)
                .mapMulti((value, downstream) -> {
                    downstream.accept(value);
                    downstream.accept(-value);
                })
                .toArray();
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Stream.toList() and mapMulti (Java 16) ==");
        List<String> upper = upperCase(List.of("a", "b"));
        out.println("upperCase([a, b])         = " + upper);
        try {
            upper.add("C");
        } catch (UnsupportedOperationException e) {
            out.println("toList() result is unmodifiable: add -> UnsupportedOperationException");
        }
        out.println("Stream.of(a, null, b).toList() = " + withNulls());
        try {
            Stream.of("a", null).collect(Collectors.toUnmodifiableList());
        } catch (NullPointerException e) {
            out.println("Collectors.toUnmodifiableList() with null -> NullPointerException");
        }
        out.println("flatten([1, [2, [3, 4]], \"x\", [5]]) = " + flatten(List.of(1, List.of(2, List.of(3, 4)), "x", List.of(5))));
        out.println("explodeOrders([pen:2, cup:1, box:0]) = " + explodeOrders(List.of("pen:2", "cup:1", "box:0")));
        out.println("digitSum([123, 45])       = " + digitSum(List.of("123", "45")));
        out.println("plusMinus(3)              = " + Arrays.toString(plusMinus(3)));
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
