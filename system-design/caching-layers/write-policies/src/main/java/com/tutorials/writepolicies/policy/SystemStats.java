package com.tutorials.writepolicies.policy;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Counters of one {@link CacheSystem}, kept by the policy code (the nodes and the database
 * keep their own).
 *
 * @author Animesh Kumar Dubey
 */
public final class SystemStats {

    /** Reads served from the cache (including after a wait). */
    public final AtomicLong cacheHits = new AtomicLong();
    /** Reads that loaded from the database and filled the cache. */
    public final AtomicLong dbLoads = new AtomicLong();
    /** Reads served from the database without a fill (cache node unreachable, waited too long). */
    public final AtomicLong dbFallbackReads = new AtomicLong();
    /** Times a reader waited for another reader's lease or load. */
    public final AtomicLong waits = new AtomicLong();
    /** Cache calls that failed (node down or timed out). */
    public final AtomicLong cacheErrors = new AtomicLong();
    /** Reads that failed (database error on a miss). */
    public final AtomicLong readErrors = new AtomicLong();
    /** Writes that failed. */
    public final AtomicLong writeErrors = new AtomicLong();
    /** Writes acknowledged. */
    public final AtomicLong writesAcked = new AtomicLong();
    /** Write-back writes that went straight to the database because the owner was unreachable. */
    public final AtomicLong fallbackWrites = new AtomicLong();
    /** Write-back writes refused because the buffer was full. */
    public final AtomicLong backPressureRejects = new AtomicLong();
    /** Write-back writes that flushed a batch themselves because the buffer was full. */
    public final AtomicLong inlineFlushes = new AtomicLong();
    /** Background flushes that wrote a batch. */
    public final AtomicLong flushes = new AtomicLong();
    /** Rows sent to the database by flushes. */
    public final AtomicLong flushedRows = new AtomicLong();
    /** Flush batches the database refused (retried later). */
    public final AtomicLong flushFailures = new AtomicLong();
    /** Invalidations queued after a failed cache call. */
    public final AtomicLong invalidationsQueued = new AtomicLong();
    /** Queued invalidations that reached a node. */
    public final AtomicLong invalidationsRepaired = new AtomicLong();
    /** Refresh-ahead reloads. */
    public final AtomicLong refreshes = new AtomicLong();
    /** Write-ahead log records replayed after a restart. */
    public final AtomicLong walReplayed = new AtomicLong();
    /** Replica copies written to the database when their primary died. */
    public final AtomicLong replicaPromoted = new AtomicLong();
    /** Dirty rows flushed during a handoff to a returning node. */
    public final AtomicLong handoffFlushed = new AtomicLong();

    /** @return every counter by name */
    public Map<String, Long> asMap() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("cacheHits", cacheHits.get());
        m.put("dbLoads", dbLoads.get());
        m.put("dbFallbackReads", dbFallbackReads.get());
        m.put("waits", waits.get());
        m.put("cacheErrors", cacheErrors.get());
        m.put("readErrors", readErrors.get());
        m.put("writeErrors", writeErrors.get());
        m.put("writesAcked", writesAcked.get());
        m.put("fallbackWrites", fallbackWrites.get());
        m.put("backPressureRejects", backPressureRejects.get());
        m.put("inlineFlushes", inlineFlushes.get());
        m.put("flushes", flushes.get());
        m.put("flushedRows", flushedRows.get());
        m.put("flushFailures", flushFailures.get());
        m.put("invalidationsQueued", invalidationsQueued.get());
        m.put("invalidationsRepaired", invalidationsRepaired.get());
        m.put("refreshes", refreshes.get());
        m.put("walReplayed", walReplayed.get());
        m.put("replicaPromoted", replicaPromoted.get());
        m.put("handoffFlushed", handoffFlushed.get());
        return m;
    }
}
