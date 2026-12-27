package com.tutorials.parking.payment;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Request-level idempotency for the gate API ({@code Idempotency-Key} header). A gate that
 * timed out waiting for an answer sends the same request again with the same key and gets the
 * stored answer, so a retried entry does not print a second ticket and a retried exit does not
 * charge or open twice. Same pattern as the idempotency-keys lesson:
 *
 * <ul>
 *   <li>first request with a key: {@code NEW}, the caller does the work and calls
 *       {@link #complete};</li>
 *   <li>same key, same request, finished: {@code REPLAY} with the stored answer;</li>
 *   <li>same key while the first is still running: {@code IN_PROGRESS} (409, retry later);</li>
 *   <li>same key, different request body: {@code MISMATCH} (422): a client bug, never
 *       silently answered with someone else's result.</li>
 * </ul>
 * Only final answers are stored. A 503 ("payment provider down, try again") is not, or every
 * retry would be told 503 forever; {@link #abandon} frees the key instead.
 *
 * @author Animesh Kumar Dubey
 */
public final class IdempotencyStore {

    /** Outcome of {@link #begin}. */
    public enum Begin {
        /** First time: do the work. */
        NEW,
        /** Seen and finished: return the stored answer. */
        REPLAY,
        /** Seen and still running. */
        IN_PROGRESS,
        /** Seen with a different request. */
        MISMATCH
    }

    /**
     * A stored answer.
     *
     * @param status HTTP status
     * @param body   response body
     */
    public record Stored(int status, Map<String, Object> body) {
    }

    private static final class Entry {
        final String fingerprint;
        final long createdMillis;
        volatile Stored answer;

        Entry(String fingerprint, long createdMillis) {
            this.fingerprint = fingerprint;
            this.createdMillis = createdMillis;
        }
    }

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final long ttlMillis;
    private final AtomicLong replays = new AtomicLong();

    /**
     * @param ttlMillis how long keys are kept (24 h in the examples)
     */
    public IdempotencyStore(long ttlMillis) {
        this.ttlMillis = ttlMillis;
    }

    /**
     * Claims a key.
     *
     * @param key         idempotency key (scoped by the caller, e.g. site and gate)
     * @param fingerprint the request's identity (method, path, body fields that matter)
     * @param nowMillis   now
     * @return what to do
     */
    public Begin begin(String key, String fingerprint, long nowMillis) {
        Entry fresh = new Entry(fingerprint, nowMillis);
        Entry e = entries.putIfAbsent(key, fresh);
        if (e == null) {
            return Begin.NEW;
        }
        if (nowMillis - e.createdMillis > ttlMillis && entries.replace(key, e, fresh)) {
            return Begin.NEW;
        }
        if (!e.fingerprint.equals(fingerprint)) {
            return Begin.MISMATCH;
        }
        if (e.answer == null) {
            return Begin.IN_PROGRESS;
        }
        replays.incrementAndGet();
        return Begin.REPLAY;
    }

    /**
     * @param key key
     * @return the stored answer, or null
     */
    public Stored answer(String key) {
        Entry e = entries.get(key);
        return e == null ? null : e.answer;
    }

    /**
     * Stores the final answer.
     *
     * @param key    key
     * @param answer answer
     */
    public void complete(String key, Stored answer) {
        Entry e = entries.get(key);
        if (e != null) {
            e.answer = answer;
        }
    }

    /**
     * Forgets a key whose request ended without a final answer, so the client may retry.
     *
     * @param key key
     */
    public void abandon(String key) {
        Entry e = entries.get(key);
        if (e != null && e.answer == null) {
            entries.remove(key, e);
        }
    }

    /**
     * Drops the answers that are older than the limit. {@link #begin} already treats them as
     * gone; without this they would stay in memory for ever, because a gate never sends an old
     * key again. A request that is still running keeps its key.
     *
     * @param nowMillis now
     * @return keys dropped
     */
    public int purge(long nowMillis) {
        int before = entries.size();
        entries.values().removeIf(e -> e.answer != null && nowMillis - e.createdMillis > ttlMillis);
        return Math.max(0, before - entries.size());
    }

    /**
     * @param key key
     * @return whether the key was ever used (and is still kept)
     */
    public boolean seen(String key) {
        return entries.containsKey(key);
    }

    /** @return answers served from the store */
    public long replays() {
        return replays.get();
    }

    /** @return keys kept */
    public int size() {
        return entries.size();
    }
}
