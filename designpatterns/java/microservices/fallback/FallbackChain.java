package microservices.fallback;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Degrades gracefully instead of failing: the Fallback pattern.
 *
 * <pre>
 * primary(key) ok ------------------&gt; value                 (PRIMARY, cache refreshed)
 * primary fails -&gt; cache has key ----&gt; last known good value  (CACHE)
 *               -&gt; cache miss ------&gt; defaultSupplier.get()  (DEFAULT)
 *               -&gt; nothing left ----&gt; NoFallbackLeftException
 * </pre>
 *
 * <p>The cache holds only values the primary really produced: failures never write to it, and a
 * default is never cached (it would hide the real value the next time the primary fails). A
 * failing default supplier is one more failed step. Behaviour matches {@code fallback.json}.
 *
 * @param <V> value type
 *
 * @author Animesh Kumar Dubey
 */
public final class FallbackChain<V> {

    private final Function<String, V> primary;
    private final Supplier<V> defaultSupplier;
    private final Map<String, V> cache = new HashMap<>();

    /**
     * A chain without a static default.
     *
     * @param primary the real call; a thrown {@link RuntimeException} is a failure
     */
    public FallbackChain(Function<String, V> primary) {
        this(primary, null);
    }

    /**
     * A chain with a static default.
     *
     * @param primary the real call; a thrown {@link RuntimeException} is a failure
     * @param defaultSupplier returns the static default, may itself fail; {@code null} = none
     */
    public FallbackChain(Function<String, V> primary, Supplier<V> defaultSupplier) {
        this.primary = primary;
        this.defaultSupplier = defaultSupplier;
    }

    /**
     * The last known good value for a key.
     *
     * @param key the key
     * @return the cached value, if any
     */
    public synchronized Optional<V> cached(String key) {
        return Optional.ofNullable(cache.get(key));
    }

    /**
     * The best value available for a key.
     *
     * @param key the key
     * @return the value and its source
     * @throws NoFallbackLeftException if primary, cache and default all failed
     */
    public FallbackResult<V> get(String key) {
        Map<FallbackSource, String> failures = new EnumMap<>(FallbackSource.class);
        try {
            V value = primary.apply(key);
            synchronized (this) {
                cache.put(key, value);
            }
            return new FallbackResult<>(value, FallbackSource.PRIMARY);
        } catch (RuntimeException e) {
            failures.put(FallbackSource.PRIMARY, describe(e));
        }
        Optional<V> cachedValue = cached(key);
        if (cachedValue.isPresent()) {
            return new FallbackResult<>(cachedValue.get(), FallbackSource.CACHE);
        }
        failures.put(FallbackSource.CACHE, "no cached value");
        if (defaultSupplier == null) {
            failures.put(FallbackSource.DEFAULT, "no default configured");
        } else {
            try {
                return new FallbackResult<>(defaultSupplier.get(), FallbackSource.DEFAULT);
            } catch (RuntimeException e) {
                failures.put(FallbackSource.DEFAULT, describe(e));
            }
        }
        throw new NoFallbackLeftException(key, failures);
    }

    private static String describe(RuntimeException e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
