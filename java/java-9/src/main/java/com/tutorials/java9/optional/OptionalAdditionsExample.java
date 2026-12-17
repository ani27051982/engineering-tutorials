package com.tutorials.java9.optional;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.stream.Collectors;

/**
 * Optional additions in Java 9 (Standard): {@code ifPresentOrElse}, {@code or} and
 * {@code stream()} (also {@code OptionalInt/Long/Double.stream()} and {@code ifPresentOrElse}).
 *
 * <ul>
 *   <li>{@code ifPresentOrElse(action, emptyAction)}: Java 8's {@code ifPresent} had no "else",
 *       so people fell back to {@code isPresent()/get()}.</li>
 *   <li>{@code or(() -> otherOptional)}: like {@code orElseGet} but stays an Optional, so you can
 *       chain fallbacks (cache, then database, then remote) lazily.</li>
 *   <li>{@code stream()}: zero or one element, so a {@code Stream<Optional<T>>} flattens with
 *       {@code flatMap(Optional::stream)} instead of {@code filter(isPresent).map(get)}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class OptionalAdditionsExample {

    private OptionalAdditionsExample() {
    }

    /** Pretend caches: each level may or may not know the value. */
    private static final Map<String, String> CACHE = Map.of("k1", "from-cache");
    private static final Map<String, String> DATABASE = Map.of("k1", "from-db", "k2", "from-db");

    /**
     * Records which lookups ran, to show that {@code or} is lazy.
     *
     * @param key the key
     * @param trace receives one entry per lookup performed
     * @return the first hit across cache, database and a default
     */
    public static Optional<String> lookup(String key, List<String> trace) {
        return fromCache(key, trace)
                .or(() -> fromDatabase(key, trace))           // only runs when the cache missed
                .or(() -> key.startsWith("k") ? Optional.of("default") : Optional.empty());
    }

    private static Optional<String> fromCache(String key, List<String> trace) {
        trace.add("cache");
        return Optional.ofNullable(CACHE.get(key));
    }

    private static Optional<String> fromDatabase(String key, List<String> trace) {
        trace.add("db");
        return Optional.ofNullable(DATABASE.get(key));
    }

    /**
     * ifPresentOrElse handles both cases with callbacks.
     *
     * @param value the optional
     * @return what the callbacks recorded
     */
    public static String describe(Optional<String> value) {
        StringBuilder sb = new StringBuilder();
        value.ifPresentOrElse(v -> sb.append("got ").append(v), () -> sb.append("nothing"));
        return sb.toString();
    }

    /**
     * Optional.stream flattens a list of optionals.
     *
     * @param keys keys to look up
     * @return the values found, skipping misses
     */
    public static List<String> foundValues(List<String> keys) {
        return keys.stream()
                .map(k -> lookup(k, new ArrayList<>()))
                .flatMap(Optional::stream) // Java 8: .filter(Optional::isPresent).map(Optional::get)
                .collect(Collectors.toList());
    }

    /**
     * Primitive optionals got stream() and ifPresentOrElse too.
     *
     * @param value an OptionalInt
     * @return the sum of its stream (0 when empty)
     */
    public static int sumOf(OptionalInt value) {
        return value.stream().sum();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Optional additions (Standard in Java 9) ==");
        for (String key : List.of("k1", "k2", "k3", "x")) {
            List<String> trace = new ArrayList<>();
            Optional<String> v = lookup(key, trace);
            out.println("lookup(" + key + ") = " + v + " after trying " + trace);
        }
        out.println("ifPresentOrElse: " + describe(Optional.of("a")) + " / " + describe(Optional.empty()));
        out.println("flatMap(Optional::stream): " + foundValues(List.of("k1", "x", "k2")));
        out.println("OptionalInt.stream().sum(): " + sumOf(OptionalInt.of(5)) + " / " + sumOf(OptionalInt.empty()));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
