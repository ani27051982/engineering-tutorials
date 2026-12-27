package com.tutorials.payments.idempotency;

import com.tutorials.payments.support.Hashing;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Idempotency keys: a retried request returns the first result instead of running again
 * (example 1).
 *
 * <p>The client creates a unique key per <em>intended</em> operation (one checkout) and
 * sends it with every retry of that operation. The store remembers, per key:
 * <ul>
 *   <li>a <b>fingerprint</b> of the request (SHA-256 of its canonical fields), so the same
 *       key with a different body is rejected rather than silently answered;</li>
 *   <li>its <b>state</b>: in progress while the first request runs (a concurrent retry gets
 *       {@link RequestInProgressException}, never a second execution), then completed
 *       with the stored result, which every later retry receives.</li>
 * </ul>
 * The claim on a key is taken atomically before the operation runs; that is what stops
 * two simultaneous retries from both charging. If the operation throws, the claim is
 * dropped so the client may retry. An operation may therefore throw only while running it
 * again is safe: once a charge may have left for the provider, it must return what it
 * knows ("unknown" is an answer), never throw.
 *
 * <p>Keys expire after a time to live (24 hours here, a common choice); after that the
 * same key is treated as new. Expired keys are dropped whenever a new one is claimed, so
 * memory holds one time to live of keys, not every key ever sent. Production stores keep
 * this table in the same database transaction as the payment row, or in Redis with
 * {@code SET NX}.
 *
 * @author Animesh Kumar Dubey
 */
public final class IdempotencyStore {

    private enum State { IN_PROGRESS, COMPLETED }

    private static final class Entry {
        final String fingerprint;
        final Instant createdAt;
        State state = State.IN_PROGRESS;
        Object result;

        Entry(String fingerprint, Instant createdAt) {
            this.fingerprint = fingerprint;
            this.createdAt = createdAt;
        }
    }

    private final Clock clock;
    private final Duration ttl;
    /** In claim order, so the expired ones are always at the front. */
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    /**
     * @param clock injected clock (expiry)
     * @param ttl   how long a key is remembered
     */
    public IdempotencyStore(Clock clock, Duration ttl) {
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        this.clock = clock;
        this.ttl = ttl;
    }

    /**
     * A fingerprint of a request's fields: SHA-256 of the fields joined with a separator
     * that cannot appear inside them unescaped.
     *
     * @param fields the request's significant fields, in a fixed order
     * @return 64 hex characters
     */
    public static String fingerprint(Object... fields) {
        StringBuilder sb = new StringBuilder();
        for (Object f : fields) {
            String s = String.valueOf(f);
            // Length-prefix every field so ("ab","c") and ("a","bc") differ.
            sb.append(s.length()).append(':').append(s).append('|');
        }
        return Hashing.sha256Hex(sb.toString());
    }

    /**
     * Runs {@code operation} once per key.
     *
     * @param key         the client's idempotency key (scope it per client before calling)
     * @param fingerprint fingerprint of the request
     * @param operation   the work; its result is stored
     * @param <T>         result type
     * @return the new or the stored result
     * @throws IdempotencyKeyReusedException if the key was used with another fingerprint
     * @throws RequestInProgressException    if the first request with this key is still running
     */
    @SuppressWarnings("unchecked")
    public <T> IdempotentResult<T> execute(String key, String fingerprint, Supplier<T> operation) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("an idempotency key is required");
        }
        Entry claim;
        synchronized (this) {
            dropExpired();
            Entry existing = entries.get(key);
            if (existing != null) {
                if (!existing.fingerprint.equals(fingerprint)) {
                    throw new IdempotencyKeyReusedException(key);
                }
                if (existing.state == State.IN_PROGRESS) {
                    throw new RequestInProgressException(key);
                }
                return new IdempotentResult<>((T) existing.result, true);
            }
            claim = new Entry(fingerprint, clock.instant());
            entries.put(key, claim);
        }
        // The operation runs outside the lock: other keys are not blocked by a slow provider.
        T result;
        try {
            result = operation.get();
        } catch (RuntimeException e) {
            synchronized (this) {
                entries.remove(key, claim); // only ours: it may have expired and been claimed again
            }
            throw e;
        }
        synchronized (this) {
            claim.result = result;
            claim.state = State.COMPLETED;
        }
        return new IdempotentResult<>(result, false);
    }

    /** @return keys currently remembered (expired ones are dropped first) */
    public synchronized int size() {
        dropExpired();
        return entries.size();
    }

    private void dropExpired() {
        Iterator<Entry> oldest = entries.values().iterator();
        while (oldest.hasNext() && expired(oldest.next())) {
            oldest.remove();
        }
    }

    private boolean expired(Entry e) {
        return !clock.instant().isBefore(e.createdAt.plus(ttl));
    }
}
