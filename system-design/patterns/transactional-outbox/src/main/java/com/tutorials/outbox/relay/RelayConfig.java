package com.tutorials.outbox.relay;

import com.tutorials.outbox.support.Backoff;

/**
 * Tuning of a polling relay.
 *
 * @param batchSize rows claimed per claim query (per partition)
 * @param leaseMs   a claim expires after this long; a crashed or paused relay's rows are
 *                  then claimed again by another relay (which is where duplicates come from)
 * @param backoff   jittered back-off after a retryable publish failure (per row and per
 *                  partition, so a down broker is not hammered)
 * @param orderPerAggregate true (the default) claims a row only if the earlier pending rows
 *                  of its aggregate are claimable too; false is plain SKIP LOCKED, which
 *                  lets two relays publish one aggregate's events out of order (kept only
 *                  to demonstrate that anomaly)
 * @author Animesh Kumar Dubey
 */
public record RelayConfig(int batchSize, long leaseMs, Backoff backoff, boolean orderPerAggregate) {

    /** Validates. */
    public RelayConfig {
        if (batchSize < 1 || leaseMs < 1) {
            throw new IllegalArgumentException("batchSize and leaseMs must be >= 1");
        }
    }

    /**
     * Key-ordered claims (the safe default).
     *
     * @param batchSize rows per claim
     * @param leaseMs   claim lease
     * @param backoff   retry back-off
     */
    public RelayConfig(int batchSize, long leaseMs, Backoff backoff) {
        this(batchSize, leaseMs, backoff, true);
    }

    /** @return 100 rows per claim, 5 s leases, back-off 50 ms doubling to 5 s */
    public static RelayConfig defaults() {
        return new RelayConfig(100, 5_000, new Backoff(50, 5_000));
    }

    /** @return a copy with plain SKIP LOCKED claims (no per-aggregate order) */
    public RelayConfig unordered() {
        return new RelayConfig(batchSize, leaseMs, backoff, false);
    }
}
