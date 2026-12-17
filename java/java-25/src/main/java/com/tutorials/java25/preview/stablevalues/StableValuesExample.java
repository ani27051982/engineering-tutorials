package com.tutorials.java25.preview.stablevalues;

import java.io.PrintStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Stable values (JEP 502, PREVIEW in Java 25, first preview; renamed "lazy constants" in Java 26,
 * JEP 526): a holder that is set <em>at most once</em> and is then treated by the JIT like a
 * {@code final} field (constant-folded), but can be initialised lazily, at any time.
 *
 * <p>The problem it solves: {@code final} fields must be set in the constructor or class
 * initialiser, so expensive objects (loggers, connections, caches) are created at start-up even
 * if never used. Lazy alternatives (double-checked locking, holder classes, {@code volatile})
 * are error-prone and are not constant-folded. A {@link StableValue} gives lazy, thread-safe,
 * at-most-once initialisation with final-field performance.
 *
 * <p>API tour (Java 25 names):
 * <ul>
 *   <li>{@code StableValue.of()}, then {@code orElseSet(supplier)}: compute on first use;</li>
 *   <li>{@code trySet}/{@code setOrThrow}: set imperatively, only the first set wins;</li>
 *   <li>{@code StableValue.supplier(...)}: a memoizing {@link Supplier};</li>
 *   <li>{@code StableValue.list(n, f)} and {@code StableValue.map(keys, f)}: collections whose
 *       elements are each computed once, on first access.</li>
 * </ul>
 * Requires {@code --enable-preview} on JDK 25. [PREVIEW in Java 25, JEP 502]
 *
 * @author Animesh Kumar Dubey
 */
public final class StableValuesExample {

    private StableValuesExample() {
    }

    /** A component with a lazily created, expensive dependency. */
    public static final class ReportService {
        /** Counts how often the "expensive" formatter is built; tests assert it stays at 1. */
        private final AtomicInteger builds = new AtomicInteger();
        // The stable holder itself is final; its CONTENT is set later, once.
        private final StableValue<String> header = StableValue.of();

        /**
         * Returns the header, computing it on first use only.
         *
         * @return the header text
         */
        public String header() {
            return header.orElseSet(() -> {
                builds.incrementAndGet();
                return "== Quarterly report ==";
            });
        }

        /**
         * How many times the header was computed.
         *
         * @return the build count
         */
        public int builds() {
            return builds.get();
        }

        /**
         * Whether the header has been computed yet (never triggers computation).
         *
         * @return true once set
         */
        public boolean headerReady() {
            return header.isSet();
        }
    }

    /**
     * Shows that only the first {@code trySet} wins.
     *
     * @return results of two trySet calls and the final content, e.g. "true,false,first"
     */
    public static String firstSetWins() {
        StableValue<String> value = StableValue.of();
        boolean a = value.trySet("first");
        boolean b = value.trySet("second");
        return a + "," + b + "," + value.orElseThrow();
    }

    /**
     * A memoizing supplier: the underlying supplier runs once however often get() is called.
     *
     * @param calls how many times to call get()
     * @return how many times the underlying supplier ran
     */
    public static int supplierRuns(int calls) {
        AtomicInteger runs = new AtomicInteger();
        Supplier<String> lazy = StableValue.supplier(() -> {
            runs.incrementAndGet();
            return "config";
        });
        for (int i = 0; i < calls; i++) {
            lazy.get();
        }
        return runs.get();
    }

    /**
     * A stable list: element i is computed when first read, and only once.
     *
     * @param size list size
     * @param reads indices to read, in order (repeats allowed)
     * @param computed receives each index the first time it is computed
     * @return the values read
     */
    public static List<Integer> squares(int size, int[] reads, List<Integer> computed) {
        List<Integer> squares = StableValue.list(size, i -> {
            computed.add(i);
            return i * i;
        });
        return java.util.Arrays.stream(reads).mapToObj(squares::get).toList();
    }

    /**
     * A stable map with a fixed key set; values computed on first lookup.
     *
     * @param key key to look up
     * @return the value, e.g. the length of the key
     */
    public static int lengthOf(String key) {
        Map<String, Integer> lengths = StableValue.map(Set.of("java", "stable", "value"), String::length);
        return lengths.get(key);
    }

    /**
     * Prints the walkthrough. [PREVIEW in Java 25, JEP 502]
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Stable values [PREVIEW in Java 25, JEP 502] ==");
        ReportService service = new ReportService();
        out.println("header ready before first use: " + service.headerReady());
        out.println("header() = " + service.header() + ", called again = " + service.header());
        out.println("header computed " + service.builds() + " time(s), ready now: " + service.headerReady());
        out.println("trySet(first), trySet(second), content -> " + firstSetWins());
        out.println("StableValue.supplier: 5 get() calls ran the supplier " + supplierRuns(5) + " time(s)");
        List<Integer> computed = new java.util.ArrayList<>();
        out.println("StableValue.list squares read [3,1,3] -> " + squares(5, new int[] {3, 1, 3}, computed) + ", computed indices " + computed);
        out.println("StableValue.map lengths.get(\"stable\") = " + lengthOf("stable"));
    }

    /**
     * Runs the demo on the console (needs --enable-preview).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
