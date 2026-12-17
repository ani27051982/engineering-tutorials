package com.tutorials.java22.preview.gatherers;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Gatherer;
import java.util.stream.Gatherers;
import java.util.stream.Stream;

/**
 * Stream gatherers (JEP 461, <strong>PREVIEW in Java 22</strong>; standard in Java 24): custom
 * intermediate stream operations via {@code Stream.gather(Gatherer)}.
 *
 * <p>Streams have a fixed menu of intermediate operations ({@code map}, {@code filter},
 * {@code distinct}, ...). Anything else, e.g. "group into windows of 3", "running total", "distinct
 * by a key", had to be forced into a collector (losing laziness) or written as a loop. A
 * {@link Gatherer} is to intermediate operations what a {@code Collector} is to terminal ones:
 * <ul>
 *   <li>an <b>initializer</b> creates private state;</li>
 *   <li>an <b>integrator</b> receives each element and may push zero or more results downstream,
 *       and may return {@code false} to stop early (short-circuit);</li>
 *   <li>a <b>finisher</b> may push final results when input ends;</li>
 *   <li>an optional <b>combiner</b> enables parallel evaluation.</li>
 * </ul>
 * Built-ins in {@link Gatherers}: {@code windowFixed}, {@code windowSliding}, {@code fold},
 * {@code scan}, {@code mapConcurrent}.
 *
 * @author Animesh Kumar Dubey
 */
public final class GatherersExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 22, JEP 461]";

    private GatherersExample() {
    }

    /**
     * Fixed-size windows; the last one may be shorter.
     *
     * @param values input
     * @param size window size (positive)
     * @return the windows
     */
    public static List<List<Integer>> fixedWindows(List<Integer> values, int size) {
        return values.stream().gather(Gatherers.windowFixed(size)).toList();
    }

    /**
     * Sliding windows, e.g. for moving averages.
     *
     * @param values input
     * @param size window size
     * @return the windows
     */
    public static List<List<Integer>> slidingWindows(List<Integer> values, int size) {
        return values.stream().gather(Gatherers.windowSliding(size)).toList();
    }

    /**
     * Running totals with {@code scan}: emits every intermediate result.
     *
     * @param values input
     * @return prefix sums
     */
    public static List<Integer> runningTotals(List<Integer> values) {
        return values.stream().gather(Gatherers.scan(() -> 0, Integer::sum)).toList();
    }

    /**
     * Folds the stream into one value, emitted as a one-element stream (unlike {@code reduce},
     * the result type may differ from the element type).
     *
     * @param values input
     * @return the values concatenated as text
     */
    public static String foldToText(List<Integer> values) {
        return values.stream()
                .gather(Gatherers.fold(() -> "", (text, n) -> text + n))
                .findFirst()
                .orElseThrow();
    }

    /**
     * A custom gatherer: keeps the first element for each key (distinct by key), sequential, with
     * a {@code HashSet} as private state.
     *
     * @param keyExtractor computes the key
     * @param <T> element type
     * @param <K> key type
     * @return the gatherer
     */
    public static <T, K> Gatherer<T, ?, T> distinctBy(Function<? super T, ? extends K> keyExtractor) {
        return Gatherer.<T, Set<K>, T>ofSequential(
                HashSet::new,                                          // initializer: per-stream state
                Gatherer.Integrator.ofGreedy((seen, element, downstream) -> {
                    // push only the first element per key; greedy = never stops early itself
                    if (seen.add(keyExtractor.apply(element))) {
                        return downstream.push(element);
                    }
                    return true;
                }));
    }

    /**
     * A short-circuiting custom gatherer: passes elements through until (and including) the first
     * one matching {@code stop}, then ends the stream.
     *
     * @param stop the stop condition
     * @param <T> element type
     * @return the gatherer
     */
    public static <T> Gatherer<T, ?, T> takeUntilIncluding(java.util.function.Predicate<? super T> stop) {
        return Gatherer.of((Gatherer.Integrator<Void, T, T>) (state, element, downstream) -> {
            // push() returns false when downstream wants no more; returning false from the
            // integrator tells the stream to stop pulling elements (short-circuit).
            return downstream.push(element) && !stop.test(element);
        });
    }

    /**
     * Gatherers compose: {@code a.andThen(b)} is one gatherer.
     *
     * @param words input words
     * @return distinct-by-first-letter words, in windows of two
     */
    public static List<List<String>> composed(List<String> words) {
        Gatherer<String, ?, String> distinct = distinctBy(w -> w.charAt(0));
        return words.stream().gather(distinct.andThen(Gatherers.windowFixed(2))).toList();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Stream gatherers " + STATUS + " ==");
        List<Integer> one2seven = List.of(1, 2, 3, 4, 5, 6, 7);
        out.println("windowFixed(3) = " + fixedWindows(one2seven, 3));
        out.println("windowSliding(3) = " + slidingWindows(List.of(1, 2, 3, 4, 5), 3));
        out.println("scan(+) = " + runningTotals(List.of(1, 2, 3, 4)));
        out.println("fold(concat) = " + foldToText(List.of(1, 2, 3)));
        out.println("distinctBy(length) = "
                + Stream.of("a", "bb", "c", "dd", "eee").gather(distinctBy(String::length)).toList());
        out.println("takeUntilIncluding(>3) on an infinite stream = "
                + Stream.iterate(1, i -> i + 1).gather(takeUntilIncluding(i -> i > 3)).toList());
        out.println("composed = " + composed(List.of("apple", "avocado", "banana", "cherry", "blueberry", "date")));
        List<String> parallelSafe = new ArrayList<>(Stream.of(3, 1, 2)
                .gather(Gatherers.mapConcurrent(4, i -> "task" + i)).toList());
        out.println("mapConcurrent(4) keeps encounter order = " + parallelSafe);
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
