package com.tutorials.java24.gatherers;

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
 * Stream gatherers (JEP 485, standard in Java 24 after previews in 22 and 23): a new intermediate
 * operation {@code Stream.gather(Gatherer)} that lets you write your own intermediate operations,
 * the way {@code collect(Collector)} lets you write your own terminal operations.
 *
 * <p>The problem it solves: the built-in intermediate operations (map, filter, flatMap, distinct,
 * limit...) cannot express "group into windows of 3", "running total", "distinct by a key" or
 * "stop after the first element that matches, but include it". Such logic used to force you out of
 * the stream into a loop. A {@link Gatherer} can keep state, emit any number of elements per
 * input, stop early (short-circuit) and even run in parallel.
 *
 * <p>Built-ins in {@link Gatherers}:
 * <ul>
 *   <li>{@code windowFixed(n)}: [1,2,3,4,5] to [[1,2],[3,4],[5]];</li>
 *   <li>{@code windowSliding(n)}: [1,2,3,4] to [[1,2],[2,3],[3,4]];</li>
 *   <li>{@code fold(init, f)}: one result at the end (like reduce, but ordered and typed);</li>
 *   <li>{@code scan(init, f)}: every intermediate result (running totals);</li>
 *   <li>{@code mapConcurrent(n, f)}: map with at most n concurrent virtual threads, order kept.</li>
 * </ul>
 * A custom gatherer is built from up to four functions: initializer (state), integrator (per
 * element; returns false to stop), combiner (parallel), finisher (at the end).
 *
 * @author Animesh Kumar Dubey
 */
public final class GatherersExample {

    private GatherersExample() {
    }

    /**
     * Groups elements into lists of {@code size}; the last one may be shorter.
     *
     * @param values input
     * @param size window size, at least 1
     * @return the windows
     * @throws IllegalArgumentException if size is less than 1
     */
    public static List<List<Integer>> fixedWindows(List<Integer> values, int size) {
        return values.stream().gather(Gatherers.windowFixed(size)).toList();
    }

    /**
     * Overlapping windows, e.g. for moving averages.
     *
     * @param values input
     * @param size window size, at least 1
     * @return the windows
     */
    public static List<List<Integer>> slidingWindows(List<Integer> values, int size) {
        return values.stream().gather(Gatherers.windowSliding(size)).toList();
    }

    /**
     * Running totals with {@code scan}.
     *
     * @param values input
     * @return prefix sums
     */
    public static List<Integer> runningTotals(List<Integer> values) {
        return values.stream().gather(Gatherers.scan(() -> 0, Integer::sum)).toList();
    }

    /**
     * Joins numbers into one string with {@code fold}: the result type (String) differs from the
     * element type (Integer), which {@code reduce} cannot do without a combiner.
     *
     * @param values input
     * @return e.g. "1-2-3"
     */
    public static String foldToString(List<Integer> values) {
        return values.stream()
                .gather(Gatherers.fold(() -> "", (acc, v) -> acc.isEmpty() ? String.valueOf(v) : acc + "-" + v))
                .findFirst()
                .orElse("");
    }

    /**
     * Maps with bounded concurrency on virtual threads; the output order equals the input order
     * even though the calls finish in any order.
     *
     * @param values input
     * @param maxConcurrency how many calls may run at once
     * @param slowCall the mapping (e.g. a remote call)
     * @return mapped values in input order
     */
    public static List<String> mapConcurrently(List<Integer> values, int maxConcurrency, Function<Integer, String> slowCall) {
        return values.stream().gather(Gatherers.mapConcurrent(maxConcurrency, slowCall)).toList();
    }

    /**
     * A custom sequential gatherer: keeps the first element for each key (a "distinctBy" that
     * the Stream API lacks). State = the set of keys seen so far.
     *
     * @param keyFunction extracts the key
     * @param <T> element type
     * @param <K> key type
     * @return the gatherer
     */
    public static <T, K> Gatherer<T, ?, T> distinctBy(Function<? super T, ? extends K> keyFunction) {
        return Gatherer.<T, Set<K>, T>ofSequential(
                HashSet::new,                                   // initializer: fresh state per stream
                Gatherer.Integrator.ofGreedy((seen, element, downstream) -> {
                    // ofGreedy: this integrator never stops early by itself, which lets the
                    // stream skip some bookkeeping.
                    if (seen.add(keyFunction.apply(element))) {
                        return downstream.push(element);        // emit; false if downstream is done
                    }
                    return true;                                // skip, keep going
                }));
    }

    /**
     * A short-circuiting gatherer: like takeWhile, but also emits the first element that fails
     * the test (e.g. "read lines up to and including the END marker").
     *
     * @param keepGoing the condition
     * @param <T> element type
     * @return the gatherer
     */
    public static <T> Gatherer<T, ?, T> takeUntilInclusive(java.util.function.Predicate<? super T> keepGoing) {
        return Gatherer.ofSequential((Gatherer.Integrator<Void, T, T>) (state, element, downstream) ->
                // push the element; returning false (when the condition fails) ends the stream
                downstream.push(element) && keepGoing.test(element));
    }

    /**
     * A stateless gatherer that can run in parallel ({@code Gatherer.of} with only an
     * integrator): emits each element n times. Shows that a gatherer can emit more than one
     * element per input (like flatMap).
     *
     * @param times how many copies
     * @param <T> element type
     * @return the gatherer
     */
    public static <T> Gatherer<T, ?, T> repeatEach(int times) {
        if (times < 0) {
            throw new IllegalArgumentException("times must not be negative: " + times);
        }
        return Gatherer.of((Gatherer.Integrator<Void, T, T>) (state, element, downstream) -> {
            for (int i = 0; i < times; i++) {
                if (!downstream.push(element)) {
                    return false;
                }
            }
            return true;
        });
    }

    /**
     * A gatherer with a finisher: groups consecutive equal elements into runs, emitting the last
     * run at the end of the stream (the finisher's job).
     *
     * @param <T> element type
     * @return the gatherer
     */
    public static <T> Gatherer<T, ?, List<T>> runs() {
        return Gatherer.<T, List<List<T>>, List<T>>ofSequential(
                () -> {
                    List<List<T>> holder = new ArrayList<>();
                    holder.add(new ArrayList<>());
                    return holder;                              // one-element holder for a mutable "current run"
                },
                (holder, element, downstream) -> {
                    List<T> current = holder.get(0);
                    if (!current.isEmpty() && !current.get(0).equals(element)) {
                        holder.set(0, new ArrayList<>());
                        if (!downstream.push(List.copyOf(current))) {
                            return false;
                        }
                    }
                    holder.get(0).add(element);
                    return true;
                },
                (holder, downstream) -> {                       // finisher: flush the last run
                    if (!holder.get(0).isEmpty()) {
                        downstream.push(List.copyOf(holder.get(0)));
                    }
                });
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Stream gatherers (JEP 485, standard in Java 24) ==");
        List<Integer> oneToSeven = List.of(1, 2, 3, 4, 5, 6, 7);
        out.println("windowFixed(3)   " + fixedWindows(oneToSeven, 3));
        out.println("windowSliding(3) " + slidingWindows(List.of(1, 2, 3, 4, 5), 3));
        out.println("scan (running totals) " + runningTotals(List.of(1, 2, 3, 4)));
        out.println("fold to string " + foldToString(List.of(1, 2, 3)));
        out.println("mapConcurrent(2) keeps order " + mapConcurrently(List.of(3, 1, 2), 2, n -> {
            try {
                Thread.sleep(n * 20L); // the first element is the slowest, yet stays first
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "#" + n;
        }));
        out.println("distinctBy(length) " + Stream.of("a", "bb", "c", "dd", "eee").gather(distinctBy(String::length)).toList());
        out.println("takeUntilInclusive(!END) " + Stream.of("x", "y", "END", "z").gather(takeUntilInclusive(s -> !s.equals("END"))).toList());
        out.println("repeatEach(2) " + Stream.of("a", "b").gather(repeatEach(2)).toList());
        out.println("runs " + Stream.of(1, 1, 2, 3, 3, 3).gather(runs()).toList());
        out.println("chained: windowFixed(2) then scan over sizes "
                + Stream.of(1, 2, 3, 4, 5).gather(Gatherers.<Integer>windowFixed(2).andThen(Gatherers.scan(() -> 0, (acc, w) -> acc + w.size()))).toList());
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
