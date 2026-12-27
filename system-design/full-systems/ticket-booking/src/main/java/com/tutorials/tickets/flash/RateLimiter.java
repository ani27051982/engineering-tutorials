// Author: Animesh Kumar Dubey
package com.tutorials.tickets.flash;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One token bucket per key (a user id, or a client IP). The first line of bot protection:
 * a script can click faster than a person, but not faster than its bucket refills. Full
 * buckets are forgotten by {@link #evictIdle}, so memory follows active keys only.
 *
 * <p>Thread-safe. In production the buckets live in a shared store (or each edge node
 * keeps its own with a share of the rate).
 *
 * @author Animesh Kumar Dubey
 */
public final class RateLimiter {

    private final double capacity;
    private final double ratePerSec;
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();
    private final AtomicLong allowed = new AtomicLong();
    private final AtomicLong limited = new AtomicLong();

    /**
     * @param capacity   burst per key
     * @param ratePerSec sustained rate per key
     */
    public RateLimiter(double capacity, double ratePerSec) {
        this.capacity = capacity;
        this.ratePerSec = ratePerSec;
    }

    /**
     * @param key user id or IP
     * @param now microseconds
     * @return true if the request may proceed
     */
    public boolean allow(String key, long now) {
        TokenBucket b = buckets.computeIfAbsent(key, k -> new TokenBucket(capacity, ratePerSec, now));
        boolean ok;
        synchronized (b) {
            ok = b.tryTake(now);
        }
        (ok ? allowed : limited).incrementAndGet();
        return ok;
    }

    /**
     * @param now microseconds
     * @return buckets forgotten
     */
    public int evictIdle(long now) {
        int n = 0;
        for (Map.Entry<String, TokenBucket> e : buckets.entrySet()) {
            synchronized (e.getValue()) {
                if (e.getValue().full(now) && buckets.remove(e.getKey(), e.getValue())) {
                    n++;
                }
            }
        }
        return n;
    }

    /** @return keys that have a bucket right now */
    public int keys() {
        return buckets.size();
    }

    /** @return requests allowed */
    public long allowed() {
        return allowed.get();
    }

    /** @return requests refused */
    public long limited() {
        return limited.get();
    }
}
