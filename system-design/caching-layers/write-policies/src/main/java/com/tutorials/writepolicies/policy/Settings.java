package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.support.Backoff;

/**
 * The knobs of one cache deployment, as plain fields with production-like defaults. Tests,
 * examples and the simulation copy and change them.
 *
 * @author Animesh Kumar Dubey
 */
public final class Settings {

    /** What a write does when the write-back buffer is full. */
    public enum BackPressure {
        /** Refuse the write (HTTP 503 with Retry-After). */
        REJECT,
        /** Flush a batch inline, then accept the write (the writer pays the database latency). */
        FLUSH_INLINE
    }

    /** Time to live of a cached value, in microseconds. */
    public long ttlMicros = 60_000_000;
    /** How long a tombstone guards a key against stale fills; longer than the slowest read. */
    public long tombstoneTtlMicros = 10_000_000;
    /** One round trip to a cache node. */
    public long cacheRttMicros = 250;
    /** Lease validity: also the longest time other readers wait on a hot miss. */
    public long leaseMicros = 100_000;
    /** How long a reader told to wait (lease or load in flight) sleeps before asking again. */
    public long waitMicros = 1_000;
    /** After this many waits a reader stops waiting and reads the database itself. */
    public int maxWaits = 50;
    /** A read-through load older than this is considered dead. */
    public long loadTimeoutMicros = 100_000;
    /** Refresh-ahead: reload a hit whose age passed this fraction of its TTL. */
    public double refreshAheadFactor = 0.8;
    /** Write-back: the oldest dirty record waits at most this long for a flush. */
    public long flushIntervalMicros = 100_000;
    /** Write-back: rows per database batch. */
    public int flushBatch = 100;
    /** Write-back: dirty records a node may hold before back-pressure. */
    public int maxDirty = 10_000;
    /** Write-back: what a write does when the buffer is full. */
    public BackPressure backPressure = BackPressure.REJECT;
    /** Write-back: flushes in flight per node. */
    public int maxConcurrentFlushes = 1;
    /** Write-back: never two versions of one key in flight at once (false only to show the bug). */
    public boolean orderedFlush = true;
    /** Write-back: flush an evicted dirty entry instead of dropping it (false only to show the bug). */
    public boolean flushOnEviction = true;
    /** Write-back with a log: one append and fsync. */
    public long walAppendMicros = 500;
    /** Queue and retry an invalidation whose cache call failed (false only to show the bug). */
    public boolean repairFailedCacheUpdates = true;
    /** Back-off for flush and invalidation retries. */
    public Backoff retry = new Backoff(10_000, 1_000_000);
    /** Seed for retry jitter. */
    public long seed = 7;

    /** @return a copy */
    public Settings copy() {
        Settings s = new Settings();
        s.ttlMicros = ttlMicros;
        s.tombstoneTtlMicros = tombstoneTtlMicros;
        s.cacheRttMicros = cacheRttMicros;
        s.leaseMicros = leaseMicros;
        s.waitMicros = waitMicros;
        s.maxWaits = maxWaits;
        s.loadTimeoutMicros = loadTimeoutMicros;
        s.refreshAheadFactor = refreshAheadFactor;
        s.flushIntervalMicros = flushIntervalMicros;
        s.flushBatch = flushBatch;
        s.maxDirty = maxDirty;
        s.backPressure = backPressure;
        s.maxConcurrentFlushes = maxConcurrentFlushes;
        s.orderedFlush = orderedFlush;
        s.flushOnEviction = flushOnEviction;
        s.walAppendMicros = walAppendMicros;
        s.repairFailedCacheUpdates = repairFailedCacheUpdates;
        s.retry = retry;
        s.seed = seed;
        return s;
    }
}
