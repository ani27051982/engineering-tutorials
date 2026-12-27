package structural.proxy;

import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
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
 * <p>Not thread-safe: the map and the counters are unguarded.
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

    /**
     * Runnable demo of the Proxy lesson: a caching proxy answers repeated reads without calling
     * the slow service until its TTL runs out (on a fake clock, so nothing sleeps), and an
     * access-control proxy stacked in front refuses a guest before the call goes any further.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=structural.proxy.CachingProxy}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Proxy: CachingProxy and AccessControlProxy ==");
        SlowDataService backend = new SlowDataService(Map.of("u1", "Ann", "u2", "Bob"));
        AtomicLong now = new AtomicLong(0);
        CachingProxy cache = new CachingProxy(backend, 1_000, now::get);
        System.out.println("fetch(u1) -> " + cache.fetch("u1") + " (miss, backend calls " + backend.backendCalls() + ")");
        System.out.println("fetch(u1) -> " + cache.fetch("u1") + " (hit, backend calls " + backend.backendCalls() + ")");
        // The proxy cannot see the update, so it serves the stale value until the TTL expires.
        backend.update("u1", "Ann Smith");
        now.set(500);
        System.out.println("backend.update(u1), t=500 -> " + cache.fetch("u1") + " (still cached)");
        now.set(1_000);
        System.out.println("t=1000 (TTL 1000 reached) -> " + cache.fetch("u1") + ", hits " + cache.hits()
                + ", misses " + cache.misses());
        try {
            cache.fetch("u9");
        } catch (NoSuchElementException e) {
            System.out.println("fetch(u9) -> error: " + e.getMessage());
        }

        DataService staffView = new AccessControlProxy(cache, "staff", Set.of("admin", "staff"));
        System.out.println("staff fetch(u2) -> " + staffView.fetch("u2"));
        int callsBefore = backend.backendCalls();
        DataService guestView = new AccessControlProxy(cache, "guest", Set.of("admin", "staff"));
        try {
            guestView.fetch("u2");
        } catch (AccessDeniedException e) {
            System.out.println("guest fetch(u2) -> error: " + e.getMessage() + " (backend calls unchanged: "
                    + (backend.backendCalls() == callsBefore) + ")");
        }
    }
}
