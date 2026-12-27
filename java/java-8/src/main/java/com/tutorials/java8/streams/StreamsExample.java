package com.tutorials.java8.streams;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The Stream API (JEP 107 "Bulk Data Operations for Collections", Standard in Java 8).
 *
 * <p>A stream is a pipeline: a <em>source</em> (a collection, an array, a generator),
 * zero or more <em>intermediate</em> operations that return a new stream ({@code filter},
 * {@code map}, {@code flatMap}, {@code sorted}, {@code distinct}, {@code limit}, {@code skip},
 * {@code peek}) and one <em>terminal</em> operation that produces a result or side effect
 * ({@code collect}, {@code reduce}, {@code count}, {@code forEach}, {@code anyMatch},
 * {@code findFirst}...).
 *
 * <p>Key properties shown in this class:
 * <ul>
 *   <li><strong>Declarative</strong>: say what you want, not how to loop.</li>
 *   <li><strong>Lazy</strong>: intermediate operations do nothing until a terminal operation runs,
 *       and elements flow one at a time through the whole pipeline.</li>
 *   <li><strong>Short-circuiting</strong>: {@code limit}, {@code findFirst}, {@code anyMatch}
 *       stop pulling elements as soon as the answer is known, so infinite streams work.</li>
 *   <li><strong>Single use</strong>: a stream can be consumed once; reuse throws
 *       {@link IllegalStateException}.</li>
 *   <li><strong>Non-interfering</strong>: never modify the source collection from inside the pipeline.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class StreamsExample {

    private StreamsExample() {
    }

    /**
     * The classic filter/map/collect pipeline next to the loop it replaces.
     *
     * @param words input words
     * @return upper-cased words longer than 3 characters, sorted alphabetically
     */
    public static List<String> longWordsUpperSorted(List<String> words) {
        return words.stream()
                .filter(w -> w.length() > 3)   // keep some elements
                .map(w -> w.toUpperCase(Locale.ROOT)) // transform each element, the same way on every machine
                .sorted()                       // stateful: needs to see all elements first
                .collect(Collectors.toList());  // terminal: build the result
    }

    /**
     * Same result written as a Java 7 loop, for comparison.
     *
     * @param words input words
     * @return upper-cased words longer than 3 characters, sorted alphabetically
     */
    public static List<String> longWordsUpperSortedLoop(List<String> words) {
        List<String> result = new ArrayList<>();
        for (String w : words) {
            if (w.length() > 3) {
                result.add(w.toUpperCase(Locale.ROOT));
            }
        }
        java.util.Collections.sort(result);
        return result;
    }

    /**
     * reduce with an identity: combines all elements into one value.
     *
     * @param numbers the numbers
     * @return their sum (0 for an empty list, because 0 is the identity of +)
     */
    public static int sumWithReduce(List<Integer> numbers) {
        return numbers.stream().reduce(0, Integer::sum);
    }

    /**
     * reduce without an identity returns an Optional, because an empty stream has no result.
     *
     * @param words the words
     * @return the longest word, or "(none)" for an empty list
     */
    public static String longestWord(List<String> words) {
        return words.stream()
                .reduce((a, b) -> a.length() >= b.length() ? a : b) // keeps the first on ties
                .orElse("(none)");
    }

    /**
     * flatMap: each element becomes a stream, and the streams are concatenated.
     *
     * @param sentences sentences separated by spaces
     * @return all distinct words, lower-cased, sorted
     */
    public static List<String> distinctWords(List<String> sentences) {
        return sentences.stream()
                .flatMap(s -> Arrays.stream(s.split(" "))) // Stream<String[]> would be wrong; flatMap flattens
                .map(w -> w.toLowerCase(Locale.ROOT))
                .distinct()
                .sorted()
                .collect(Collectors.toList());
    }

    /**
     * Shows laziness and element-by-element flow: the log reveals that each element goes
     * through filter and map before the next one starts, and that {@code limit(2)} stops early.
     *
     * @return the processing log
     */
    public static List<String> laziness() {
        List<String> log = new ArrayList<>();
        Stream<String> pipeline = Stream.of("a", "bb", "ccc", "dddd", "eeeee")
                .peek(s -> log.add("source " + s))
                .filter(s -> {
                    log.add("filter " + s);
                    return s.length() % 2 == 1; // keep odd lengths
                })
                .map(s -> {
                    log.add("map " + s);
                    return s.toUpperCase();
                })
                .limit(2);
        log.add("pipeline built, nothing ran yet: " + log.isEmpty());
        List<String> result = pipeline.collect(Collectors.toList());
        log.add("result " + result + " ('dddd' and 'eeeee' were never pulled)");
        return log;
    }

    /**
     * Infinite sources made finite with short-circuiting operations.
     *
     * @return the first five powers of two and five pseudo-random dice rolls with a fixed seed
     */
    public static String infiniteSources() {
        // Stream.iterate(seed, f): seed, f(seed), f(f(seed)), ... forever, until limit().
        List<Integer> powers = Stream.iterate(1, x -> x * 2).limit(5).collect(Collectors.toList());
        // Random.ints is also new in Java 8. A fixed seed makes the sequence reproducible.
        List<Integer> dice = new Random(42).ints(5, 1, 7).boxed().collect(Collectors.toList());
        // Stream.generate(supplier) repeats a supplier; here a constant.
        String dashes = Stream.generate(() -> "-").limit(3).collect(Collectors.joining());
        return "powers=" + powers + ", dice(seed 42)=" + dice + ", generate=" + dashes;
    }

    /**
     * Matching and finding: all short-circuiting terminal operations.
     *
     * @param numbers the numbers
     * @return anyMatch/allMatch/noneMatch/findFirst results
     */
    public static String matching(List<Integer> numbers) {
        boolean anyNegative = numbers.stream().anyMatch(n -> n < 0);
        boolean allSmall = numbers.stream().allMatch(n -> n < 100);
        boolean noneZero = numbers.stream().noneMatch(n -> n == 0);
        String firstEven = numbers.stream().filter(n -> n % 2 == 0).findFirst()
                .map(String::valueOf).orElse("none");
        return "anyNegative=" + anyNegative + ", allSmall=" + allSmall
                + ", noneZero=" + noneZero + ", firstEven=" + firstEven;
    }

    /**
     * Shows the "single use" rule.
     *
     * @return the exception message you get when a stream is consumed twice
     */
    public static String reuseFails() {
        Stream<String> s = Stream.of("x", "y");
        s.count(); // first terminal operation consumes the stream
        try {
            s.count(); // second one is illegal
            return "no exception?";
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
    }

    /**
     * skip + limit gives simple paging.
     *
     * @param items the items
     * @param page zero-based page number
     * @param size page size, must be positive
     * @return the items on that page
     */
    public static List<String> page(List<String> items, int page, int size) {
        if (size <= 0 || page < 0) {
            throw new IllegalArgumentException("page must be >= 0 and size > 0");
        }
        return items.stream().skip((long) page * size).limit(size).collect(Collectors.toList());
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Stream API (JEP 107, Standard in Java 8) ==");
        List<String> words = Arrays.asList("stream", "map", "filter", "of", "lambda", "fold");
        out.println("pipeline: " + longWordsUpperSorted(words));
        out.println("loop:     " + longWordsUpperSortedLoop(words));
        out.println("sum via reduce: " + sumWithReduce(Arrays.asList(1, 2, 3, 4)));
        out.println("longest word: " + longestWord(words) + ", of empty list: "
                + longestWord(new ArrayList<String>()));
        out.println("flatMap distinct words: "
                + distinctWords(Arrays.asList("To be or", "not to BE")));
        out.println("-- laziness --");
        for (String line : laziness()) {
            out.println("  " + line);
        }
        out.println(infiniteSources());
        out.println(matching(Arrays.asList(3, 7, 8, 10, 15)));
        out.println("reuse: IllegalStateException: " + reuseFails());
        out.println("page 1 (size 2) of [a..e]: " + page(Arrays.asList("a", "b", "c", "d", "e"), 1, 2));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
