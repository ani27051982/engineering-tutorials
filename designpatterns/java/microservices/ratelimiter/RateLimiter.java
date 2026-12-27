package microservices.ratelimiter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * A token bucket per API key at the edge of a service: the Rate Limiter pattern.
 *
 * <p>Each key owns a bucket of {@code capacity} tokens that refills at {@code refillPerSecond}
 * tokens per second; a request takes one token, and without one it is rejected with the wait
 * until the next token ({@code retryAfterMillis}, the value behind HTTP 429 + Retry-After).
 *
 * <p>Integer maths only: buckets count <em>milli-tokens</em> (1 token = 1000), so refilling
 * {@code r} tokens per second is exactly {@code r} milli-tokens per millisecond, with no division
 * and no fraction thrown away between requests. Behaviour matches {@code ratelimiter.json}. All
 * public methods are {@code synchronized}.
 *
 * @author Animesh Kumar Dubey
 */
public final class RateLimiter {

    private static final long MILLI_PER_TOKEN = 1000;

    /** The largest capacity or refill rate whose milli-tokens still fit in a long. */
    public static final long MAX_LIMIT = Long.MAX_VALUE / MILLI_PER_TOKEN;

    private final long defaultCapacity;
    private final long defaultRefillPerSecond;
    private final LongSupplier clock;
    private final Map<String, long[]> overrides = new HashMap<>();
    private final Map<String, Bucket> buckets = new HashMap<>();

    /** Mutable bucket state; milli-tokens and the time of the last refill. */
    private static final class Bucket {
        long milliTokens;
        long lastRefill;

        Bucket(long milliTokens, long lastRefill) {
            this.milliTokens = milliTokens;
            this.lastRefill = lastRefill;
        }
    }

    /**
     * Creates a limiter with default limits for every key.
     *
     * @param capacity bucket size in tokens (the largest burst), at least 1
     * @param refillPerSecond tokens added per second, at least 1
     * @param clock current time in milliseconds
     * @throws IllegalArgumentException for invalid limits
     */
    public RateLimiter(long capacity, long refillPerSecond, LongSupplier clock) {
        checkLimits(capacity, refillPerSecond);
        this.defaultCapacity = capacity;
        this.defaultRefillPerSecond = refillPerSecond;
        this.clock = clock;
    }

    /**
     * Takes one token from the key's bucket if it has one. A new key starts with a full bucket.
     *
     * @param apiKey the client's key, not empty
     * @return the decision
     * @throws IllegalArgumentException for an empty key
     */
    public synchronized RateLimitDecision tryAcquire(String apiKey) {
        checkKey(apiKey);
        Bucket bucket = refilled(apiKey);
        if (bucket.milliTokens >= MILLI_PER_TOKEN) {
            bucket.milliTokens -= MILLI_PER_TOKEN;
            return new RateLimitDecision(true, 0, bucket.milliTokens / MILLI_PER_TOKEN);
        }
        long deficit = MILLI_PER_TOKEN - bucket.milliTokens;
        long rate = limitsFor(apiKey)[1];
        // Round up: rounding down tells the client to come back 1 ms too early.
        return new RateLimitDecision(false, (deficit + rate - 1) / rate, 0);
    }

    /**
     * Gives one key its own limits from now on. An existing bucket is first refilled up to now at
     * the old rate, then clamped to the new capacity: an override never hands out free tokens.
     *
     * @param apiKey the client's key, not empty
     * @param capacity bucket size, at least 1
     * @param refillPerSecond tokens per second, at least 1
     * @throws IllegalArgumentException for an empty key or invalid limits
     */
    public synchronized void setOverride(String apiKey, long capacity, long refillPerSecond) {
        checkKey(apiKey);
        checkLimits(capacity, refillPerSecond);
        Bucket bucket = buckets.containsKey(apiKey) ? refilled(apiKey) : null;
        overrides.put(apiKey, new long[] {capacity, refillPerSecond});
        if (bucket != null) {
            bucket.milliTokens = Math.min(bucket.milliTokens, capacity * MILLI_PER_TOKEN);
        }
    }

    /**
     * The limits that apply to a key.
     *
     * @param apiKey the client's key
     * @return {@code {capacity, refillPerSecond}}
     */
    public synchronized long[] limitsFor(String apiKey) {
        long[] override = overrides.get(apiKey);
        return override != null ? override.clone() : new long[] {defaultCapacity, defaultRefillPerSecond};
    }

    private Bucket refilled(String apiKey) {
        long now = clock.getAsLong();
        long[] limits = limitsFor(apiKey);
        long capMilli = limits[0] * MILLI_PER_TOKEN;
        Bucket bucket = buckets.get(apiKey);
        if (bucket == null) {
            bucket = new Bucket(capMilli, now);
            buckets.put(apiKey, bucket);
            return bucket;
        }
        long elapsed = now - bucket.lastRefill;
        // A clock that jumps back must neither drain the bucket nor move lastRefill back.
        if (elapsed > 0) {
            // Cap the elapsed time first so elapsed * rate cannot overflow after a long idle period.
            long needed = capMilli - bucket.milliTokens;
            long added = elapsed > (needed - 1) / limits[1] ? needed : elapsed * limits[1];
            bucket.milliTokens = Math.min(capMilli, bucket.milliTokens + added);
            bucket.lastRefill = now;
        }
        return bucket;
    }

    private static void checkLimits(long capacity, long refillPerSecond) {
        if (capacity < 1 || refillPerSecond < 1 || capacity > MAX_LIMIT || refillPerSecond > MAX_LIMIT) {
            throw new IllegalArgumentException("capacity and refillPerSecond must be from 1 to " + MAX_LIMIT);
        }
    }

    private static void checkKey(String apiKey) {
        if (apiKey == null || apiKey.isEmpty()) {
            throw new IllegalArgumentException("apiKey must not be empty");
        }
    }

    /**
     * Runnable demo of the Rate Limiter lesson on a fake clock: every API key has its own token
     * bucket, a burst up to the capacity is allowed, the next request is refused with a
     * {@code retryAfterMillis} hint, tokens refill over time, a partner key gets an override with a
     * bigger bucket, and a blank key is rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.ratelimiter.RateLimiter}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Rate Limiter: token bucket per API key ==");
        AtomicLong now = new AtomicLong();
        RateLimiter limiter = new RateLimiter(2, 1, now::get);
        System.out.println("new RateLimiter(capacity 2, refill 1/s)");
        for (int i = 1; i <= 3; i++) {
            System.out.println("t=0 free-key request " + i + " -> " + limiter.tryAcquire("free-key"));
        }
        // Buckets are per key: another client is not punished for free-key's burst.
        System.out.println("t=0 other-key -> " + limiter.tryAcquire("other-key"));
        now.set(500);
        System.out.println("t=500 free-key -> " + limiter.tryAcquire("free-key") + " (half a token refilled)");
        now.set(1_000);
        System.out.println("t=1000 free-key -> " + limiter.tryAcquire("free-key"));
        limiter.setOverride("partner-key", 100, 50);
        long[] limits = limiter.limitsFor("partner-key");
        System.out.println("setOverride(partner-key, 100, 50) -> limits [" + limits[0] + ", " + limits[1] + "], request -> "
                + limiter.tryAcquire("partner-key"));
        try {
            limiter.tryAcquire("");
        } catch (IllegalArgumentException e) {
            System.out.println("tryAcquire(\"\") -> error: " + e.getMessage());
        }
    }
}
