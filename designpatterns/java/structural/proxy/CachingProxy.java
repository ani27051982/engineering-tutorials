package structural.proxy;

import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * A caching proxy: same interface as the real service, but answers repeated requests from memory.
 *
 * <p>Entries expire after {@code ttlMillis} measured on an <em>injected</em> clock, so tests can
 * move time forward instead of sleeping. Failed lookups are not cached: a missing key today may
 * exist tomorrow, and caching errors hides recoveries.
 *
 * <p>Trade-off: a cache trades freshness for speed. Until an entry expires (or
 * {@link #invalidate(String)} is called) callers may see stale data.
 *
 * @author Animesh Kumar Dubey
 */
public final class CachingProxy implements DataService {

    private record Entry(String value, long storedAt) {
    }

    private final DataService target;
    private final long ttlMillis;
    private final LongSupplier clock;
    private final Map<String, Entry> cache = new HashMap<>();
    private int hits;
    private int misses;

    /**
     * Creates the proxy.
     *
     * @param target the real service
     * @param ttlMillis how long an entry stays fresh, positive
     * @param clock current time in milliseconds (inject a fake in tests)
     * @throws IllegalArgumentException if the TTL is not positive
     */
    public CachingProxy(DataService target, long ttlMillis, LongSupplier clock) {
        if (ttlMillis <= 0) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        this.target = target;
        this.ttlMillis = ttlMillis;
        this.clock = clock;
    }

    @Override
    public String fetch(String key) {
        long now = clock.getAsLong();
        Entry entry = cache.get(key);
        // Fresh means strictly younger than the TTL; at exactly ttlMillis the entry is stale.
        if (entry != null && now - entry.storedAt() < ttlMillis) {
            hits++;
            return entry.value();
        }
        misses++;
        String value = target.fetch(key); // may throw: nothing is cached then
        cache.put(key, new Entry(value, now));
        return value;
    }

    /**
     * Drops one cached entry so the next fetch goes to the backend.
     *
     * @param key record key
     */
    public void invalidate(String key) {
        cache.remove(key);
    }

    /**
     * Requests answered from cache.
     *
     * @return hit count
     */
    public int hits() {
        return hits;
    }

    /**
     * Requests forwarded to the target.
     *
     * @return miss count
     */
    public int misses() {
        return misses;
    }
}
