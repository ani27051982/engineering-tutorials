package creational.singleton;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Application-wide configuration held by exactly one object: the Singleton pattern.
 *
 * <p>Creation is <em>lazy</em> (nothing is built until the first {@link #getInstance()} call) and
 * <em>thread-safe</em> through double-checked locking on a {@code volatile} field:
 * <ol>
 *   <li>the unsynchronised first read makes the common path (instance already built) lock-free;</li>
 *   <li>the second read inside {@code synchronized} stops two racing threads from both creating
 *       an instance;</li>
 *   <li>{@code volatile} guarantees no thread can observe a reference to a half-constructed object.</li>
 * </ol>
 *
 * <p>If you never need {@link #resetForTesting()}, the simpler and equally safe idiom is the
 * initialization-on-demand holder class ({@code private static class Holder { static final AppConfig
 * INSTANCE = new AppConfig(); }}) or a single-element {@code enum}. A holder cannot be reset, which
 * is exactly why this lesson uses double-checked locking instead.
 *
 * <p><b>Why singletons hurt testability:</b> every caller reaches the object through a global
 * access point, so a test cannot hand in a fake, and state written by one test leaks into the next.
 * Prefer creating one object at start-up and passing it to the code that needs it (dependency
 * injection); keep the singleton only for truly process-wide resources.
 *
 * @author Animesh Kumar Dubey
 */
public final class AppConfig {

    /** The one instance; {@code volatile} so a fully constructed object is published safely. */
    private static volatile AppConfig instance;

    /** Counts constructor runs so tests can prove that only one instance was ever built. */
    private static final AtomicInteger CREATIONS = new AtomicInteger();

    /** Settings are shared by every thread, hence a concurrent map. */
    private final Map<String, String> settings = new ConcurrentHashMap<>();

    /** Private: the only way to obtain an instance is {@link #getInstance()}. */
    private AppConfig() {
        CREATIONS.incrementAndGet();
        settings.put("app.name", "tutorials");
        settings.put("app.env", "dev");
        settings.put("http.timeout.ms", "5000");
    }

    /**
     * Returns the single instance, creating it on the first call.
     *
     * @return the process-wide configuration object
     */
    public static AppConfig getInstance() {
        AppConfig local = instance; // one volatile read on the fast path
        if (local == null) {
            synchronized (AppConfig.class) {
                local = instance;
                if (local == null) {
                    local = new AppConfig();
                    instance = local;
                }
            }
        }
        return local;
    }

    /**
     * Test-only: forgets the current instance so the next {@link #getInstance()} builds a fresh
     * one with the default settings. Production code must never call this; it exists because a
     * mutable singleton otherwise leaks state between tests.
     */
    public static void resetForTesting() {
        synchronized (AppConfig.class) {
            instance = null;
            CREATIONS.set(0);
        }
    }

    /**
     * How many times the private constructor has run since the last reset.
     *
     * @return number of instances created (1 once warmed up, never more)
     */
    public static int creationCount() {
        return CREATIONS.get();
    }

    /**
     * Looks up a setting.
     *
     * @param key setting name, for example {@code "app.env"}
     * @return the value, or empty if the key is not set
     */
    public Optional<String> get(String key) {
        return Optional.ofNullable(settings.get(key));
    }

    /**
     * Looks up a setting with a fallback.
     *
     * @param key setting name
     * @param fallback value returned when the key is not set
     * @return the stored value or {@code fallback}
     */
    public String getOrDefault(String key, String fallback) {
        return settings.getOrDefault(key, fallback);
    }

    /**
     * Stores or replaces a setting.
     *
     * @param key setting name, must not be blank
     * @param value new value, must not be null
     * @throws IllegalArgumentException if the key is blank or the value is null
     */
    public void set(String key, String value) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("key must not be blank");
        }
        if (value == null) {
            throw new IllegalArgumentException("value must not be null");
        }
        settings.put(key, value);
    }

    /**
     * Runnable demo of the Singleton lesson: two look-ups return the same {@code AppConfig}, a
     * setting written through one reference is visible through the other, the constructor ran
     * exactly once, and a blank key is rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=creational.singleton.AppConfig}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Singleton: AppConfig ==");
        // Start from a clean slate so the output is the same however often main runs in one JVM.
        resetForTesting();
        AppConfig first = getInstance();
        AppConfig second = getInstance();
        System.out.println("getInstance() twice -> same object: " + (first == second)
                + " (constructor ran " + creationCount() + " time)");
        System.out.println("defaults -> app.name=" + first.getOrDefault("app.name", "?")
                + ", app.env=" + first.getOrDefault("app.env", "?")
                + ", http.timeout.ms=" + first.getOrDefault("http.timeout.ms", "?"));
        // Global shared state: a write through one reference shows up everywhere.
        first.set("feature.dark-mode", "on");
        System.out.println("set feature.dark-mode=on via first -> second.get = "
                + second.get("feature.dark-mode").orElse("<missing>"));
        System.out.println("get(\"missing.key\") -> " + second.get("missing.key")
                + ", getOrDefault -> " + second.getOrDefault("missing.key", "fallback"));
        try {
            first.set(" ", "x");
        } catch (IllegalArgumentException e) {
            System.out.println("set(\" \", \"x\") -> error: " + e.getMessage());
        }
        // The price of a singleton: tests need a back door like this to get a fresh instance.
        resetForTesting();
        System.out.println("resetForTesting() then getInstance() -> new object: "
                + (getInstance() != first) + ", feature.dark-mode now "
                + getInstance().get("feature.dark-mode").orElse("<missing>"));
        resetForTesting();
    }
}
