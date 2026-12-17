package com.tutorials.java26.preview.lazyconstants;

import java.io.PrintStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lazy constants (JEP 526, PREVIEW in Java 26, second preview; Java 25 previewed the idea as
 * "stable values", JEP 502): {@link LazyConstant} holds a value that is computed on first use,
 * at most once, and is then treated by the JVM like a {@code final} field (constant folding).
 *
 * <p>The problem it solves: a {@code static final} field is initialised eagerly when its class
 * is initialised, which slows start-up when the value is expensive (a logger, a parsed config,
 * a connection pool) and maybe never used. The usual workarounds each have a cost:
 * <ul>
 *   <li>a holder class: lazy and fast, but one extra class per field;</li>
 *   <li>double-checked locking on a {@code volatile} field: easy to get wrong, and the JVM can
 *       never constant-fold a mutable field;</li>
 *   <li>{@code AtomicReference} / {@code ConcurrentHashMap.computeIfAbsent}: thread-safe but not
 *       a constant either.</li>
 * </ul>
 * A lazy constant gives laziness, thread safety ("computed at most once, even under races") and
 * constant-folding. The API in Java 26:
 * <ul>
 *   <li>{@code LazyConstant.of(supplier)} creates it; {@code get()} computes on first call;</li>
 *   <li>{@code isInitialized()} and {@code orElse(other)} look without computing;</li>
 *   <li>{@code List.ofLazy(size, index -> value)} and {@code Map.ofLazy(keys, key -> value)}
 *       give unmodifiable collections whose elements are each computed lazily, at most once.</li>
 * </ul>
 * What changed from Java 25's {@code StableValue}: the low-level "set it yourself" methods
 * ({@code trySet}, {@code setOrThrow}, {@code orElseSet}) are gone, the factory takes the
 * computing function up front, and the collection factories moved to {@code List}/{@code Map}.
 * The value may never be {@code null} (the supplier returning null throws
 * {@link NullPointerException}); if the supplier throws, the exception reaches the caller and
 * the constant stays uninitialised, so a later {@code get()} tries again.
 * [PREVIEW in Java 26, JEP 526]
 *
 * @author Animesh Kumar Dubey
 */
public final class LazyConstantsExample {

    private LazyConstantsExample() {
    }

    /** An "expensive" object we do not want to build at class initialisation. */
    public record Config(String environment, int poolSize) {
    }

    /**
     * A service that owns a lazily created configuration. The constant is a {@code final} field
     * holding the lazy box; the box itself fills on first use.
     */
    public static final class Service {
        private final AtomicInteger loads = new AtomicInteger();
        private final LazyConstant<Config> config = LazyConstant.of(this::loadConfig);

        private Config loadConfig() {
            loads.incrementAndGet(); // counts how often the expensive part really ran
            return new Config("production", 8);
        }

        /**
         * The configuration, loaded on the first call only.
         *
         * @return the configuration
         */
        public Config config() {
            return config.get();
        }

        /**
         * Whether the configuration was loaded yet (does not trigger loading).
         *
         * @return true after the first {@link #config()}
         */
        public boolean loaded() {
            return config.isInitialized();
        }

        /**
         * The configuration if it is already there, else the fallback (never triggers loading).
         *
         * @param fallback value to return when not loaded; may be null
         * @return the loaded configuration or the fallback
         */
        public Config configOrElse(Config fallback) {
            return config.orElse(fallback);
        }

        /**
         * How many times the loader ran.
         *
         * @return 0 or 1
         */
        public int loads() {
            return loads.get();
        }
    }

    /**
     * A lazy list: element {@code i} is the i-th square, computed only when read.
     *
     * @param size list size
     * @param computed counter incremented for every computed element
     * @return the lazy, unmodifiable list
     */
    public static List<Integer> lazySquares(int size, AtomicInteger computed) {
        return List.ofLazy(size, i -> {
            computed.incrementAndGet();
            return i * i;
        });
    }

    /**
     * A lazy map: one greeting per language, each built on first lookup.
     *
     * @param computed counter incremented for every computed value
     * @return the lazy, unmodifiable map
     */
    public static Map<String, String> lazyGreetings(AtomicInteger computed) {
        return Map.ofLazy(Set.of("en", "fr", "de"), language -> {
            computed.incrementAndGet();
            return switch (language) {
                case "en" -> "Hello";
                case "fr" -> "Bonjour";
                default -> "Hallo";
            };
        });
    }

    /**
     * Shows that a failing supplier leaves the constant uninitialised and is tried again.
     *
     * @return a description of two attempts
     */
    public static String failureIsRetried() {
        AtomicInteger attempts = new AtomicInteger();
        LazyConstant<String> flaky = LazyConstant.of(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("config server not ready");
            }
            return "loaded on attempt " + attempts.get();
        });
        String first;
        try {
            first = flaky.get();
        } catch (IllegalStateException e) {
            first = "IllegalStateException(" + e.getMessage() + "), initialized=" + flaky.isInitialized();
        }
        return first + "; then " + flaky.get();
    }

    /**
     * Shows that null is not a valid value.
     *
     * @return the exception name
     */
    public static String nullIsRejected() {
        LazyConstant<String> nothing = LazyConstant.of(() -> null);
        try {
            return "got " + nothing.get();
        } catch (NullPointerException e) {
            return "NullPointerException";
        }
    }

    /**
     * Prints the walkthrough. [PREVIEW in Java 26, JEP 526]
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lazy constants [PREVIEW in Java 26, JEP 526] ==");
        Service service = new Service();
        out.println("new service: loaded=" + service.loaded() + ", orElse(null)=" + service.configOrElse(null));
        out.println("first config(): " + service.config());
        out.println("second config() same object: " + (service.config() == service.config()) + ", loads=" + service.loads());

        AtomicInteger squaresComputed = new AtomicInteger();
        List<Integer> squares = lazySquares(1_000, squaresComputed);
        out.println("List.ofLazy(1000): get(12)=" + squares.get(12) + ", get(12) again=" + squares.get(12)
                + ", elements computed=" + squaresComputed.get());

        AtomicInteger greetingsComputed = new AtomicInteger();
        Map<String, String> greetings = lazyGreetings(greetingsComputed);
        out.println("Map.ofLazy: fr=" + greetings.get("fr") + ", values computed=" + greetingsComputed.get()
                + ", containsKey(\"it\")=" + greetings.containsKey("it"));

        out.println("failing supplier: " + failureIsRetried());
        out.println("supplier returning null: " + nullIsRejected());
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
