package com.tutorials.java23.preview.gatherers;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Gatherer;
import java.util.stream.Gatherers;
import java.util.stream.Stream;

/**
 * Stream gatherers (JEP 473, <strong>second PREVIEW in Java 23</strong>; first previewed in 22 as
 * JEP 461, unchanged here, final in Java 24).
 *
 * <p>{@code Stream} has a fixed menu of intermediate operations ({@code map}, {@code filter},
 * {@code distinct}, ...). Anything else (fixed-size windows, running totals, "distinct by key",
 * "take until and including") meant collecting into a list and post-processing, or an awkward
 * custom {@code Spliterator}. {@code Stream.gather(Gatherer)} is the one extension point for
 * intermediate operations, as {@code collect(Collector)} is for terminal ones. A {@link Gatherer}
 * has four parts:
 * <ol>
 *   <li><b>initializer</b>: creates per-stream private state (optional);</li>
 *   <li><b>integrator</b>: called per element with the state and a {@code Downstream}; it may push
 *       zero, one or many results and returns {@code false} to stop early (short-circuit);</li>
 *   <li><b>combiner</b>: merges states, which enables parallel evaluation (optional);</li>
 *   <li><b>finisher</b>: runs after the last element, e.g. to flush a partial batch (optional).</li>
 * </ol>
 * Built-ins in {@link Gatherers}: {@code windowFixed}, {@code windowSliding}, {@code fold},
 * {@code scan}, {@code mapConcurrent}. Gatherers compose with {@code andThen}.
 *
 * <p>Second preview: no API change from Java 22; it was re-previewed to gather more feedback.
 *
 * @author Animesh Kumar Dubey
 */
public final class GatherersExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 23 (second preview), JEP 473]";

    private GatherersExample() {
    }

    /**
     * Splits into consecutive groups of {@code size}; the last group may be shorter.
     *
     * @param values input
     * @param size group size, at least 1
     * @return the groups
     */
    public static List<List<Integer>> fixedWindows(List<Integer> values, int size) {
        return values.stream().gather(Gatherers.windowFixed(size)).toList();
    }

    /**
     * Running totals: {@code scan} emits every intermediate result (1, 1+2, 1+2+3, ...).
     *
     * @param values input
     * @return the prefix sums
     */
    public static List<Integer> runningTotals(List<Integer> values) {
        return values.stream().gather(Gatherers.scan(() -> 0, Integer::sum)).toList();
    }

    /**
     * Moving average over a sliding window: windowSliding + map.
     *
     * @param values input
     * @param size window size
     * @return the average of each window
     */
    public static List<Double> movingAverage(List<Integer> values, int size) {
        return values.stream()
                .gather(Gatherers.windowSliding(size))
                .map(window -> window.stream().mapToInt(Integer::intValue).average().orElseThrow())
                .toList();
    }

    /**
     * A custom stateful gatherer: keeps the first element for each key, like {@code distinct()}
     * but comparing by a derived key.
     *
     * @param key the key extractor
     * @param <T> element type
     * @param <K> key type
     * @return the gatherer
     */
    public static <T, K> Gatherer<T, ?, T> distinctBy(Function<? super T, ? extends K> key) {
        return Gatherer.<T, Set<K>, T>ofSequential(
                HashSet::new,                                      // initializer: keys seen so far
                Gatherer.Integrator.ofGreedy((seen, element, downstream) -> {
                    // ofGreedy: this integrator never stops early by itself, which lets the
                    // stream skip some short-circuit bookkeeping.
                    if (seen.add(key.apply(element))) {
                        return downstream.push(element);           // false if downstream is done
                    }
                    return true;                                    // keep going
                }));
    }

    /**
     * A short-circuiting gatherer: passes elements through up to and including the first one that
     * matches {@code stop} (unlike {@code takeWhile}, which drops the matching element).
     *
     * @param stop the stop condition
     * @param <T> element type
     * @return the gatherer
     */
    public static <T> Gatherer<T, ?, T> takeUntilIncluding(Predicate<? super T> stop) {
        // Stateless, so no initializer: Gatherer.of(integrator) is also parallel-capable.
        return Gatherer.of((Gatherer.Integrator<Void, T, T>) (state, element, downstream) ->
                downstream.push(element) && !stop.test(element)); // returning false ends the stream
    }

    /**
     * A gatherer with a finisher: groups strings into batches whose total length stays within
     * {@code maxChars}; the finisher flushes the last, partial batch.
     *
     * @param maxChars maximum characters per batch (a longer single item gets its own batch)
     * @return the gatherer
     */
    public static Gatherer<String, ?, List<String>> batchByLength(int maxChars) {
        if (maxChars < 1) {
            throw new IllegalArgumentException("maxChars must be positive: " + maxChars);
        }
        // The state: the batch being filled. A local class keeps the two mutable fields together.
        class Batch {
            List<String> items = new ArrayList<>();
            int chars;
        }
        return Gatherer.<String, Batch, List<String>>ofSequential(
                Batch::new,
                (batch, item, downstream) -> {
                    if (!batch.items.isEmpty() && batch.chars + item.length() > maxChars) {
                        if (!downstream.push(List.copyOf(batch.items))) { // full: emit and start again
                            return false;                                 // nobody wants more: stop
                        }
                        batch.items.clear();
                        batch.chars = 0;
                    }
                    batch.items.add(item);
                    batch.chars += item.length();
                    return true;
                },
                (batch, downstream) -> {                           // finisher: after the last element
                    if (!batch.items.isEmpty()) {
                        downstream.push(List.copyOf(batch.items));
                    }
                });
    }

    /**
     * Composition: {@code a.andThen(b)} is one gatherer that runs a then b.
     *
     * @param words input words
     * @return distinct-by-initial words in pairs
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
        out.println("windowFixed(3) = " + fixedWindows(List.of(1, 2, 3, 4, 5, 6, 7), 3));
        out.println("scan(+) = " + runningTotals(List.of(1, 2, 3, 4)));
        out.println("movingAverage(2) = " + movingAverage(List.of(2, 4, 6, 8), 2));
        out.println("distinctBy(length) = "
                + Stream.of("a", "bb", "c", "dd", "eee").gather(distinctBy(String::length)).toList());
        out.println("takeUntilIncluding(>3) on an infinite stream = "
                + Stream.iterate(1, i -> i + 1).gather(takeUntilIncluding(i -> i > 3)).toList());
        out.println("batchByLength(8) = "
                + Stream.of("alpha", "beta", "gam", "delta", "epsilon-long", "z").gather(batchByLength(8)).toList());
        out.println("composed = " + composed(List.of("apple", "avocado", "banana", "cherry", "blueberry", "date")));
        out.println("mapConcurrent(4) keeps encounter order = "
                + Stream.of(3, 1, 2).gather(Gatherers.mapConcurrent(4, i -> "task" + i)).toList());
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
