package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.cache.CacheUnavailableException;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.db.Row;
import java.util.List;

/**
 * Write-back (write-behind): the write is acknowledged once the owning cache node holds it
 * as a dirty record; a background flush writes it to the database later.
 *
 * <pre>
 *   step 1  buffer full?  REJECT: 503   FLUSH_INLINE: write one batch first (step 4)
 *           durability    NONE: store dirty, ack
 *                         WAL: append + fsync on the node's disk
 *                         REPLICATED: copy to the replica node
 *   step 2  store dirty on the owner, ack (the key moved meanwhile: back to step 1)
 *   step 4  (inline flush) commit a batch, then back to step 1
 *   step 5  (owner or replica unreachable) write the database directly, invalidate the owner
 * </pre>
 * Without durability, everything acknowledged but not yet flushed is lost when the node
 * crashes. The log keeps it on disk (replayed at restart); the replica keeps it in a second
 * node's memory (written to the database when the failure is detected).
 *
 * @author Animesh Kumar Dubey
 */
final class WriteBackWrite extends Operation {

    private final CacheSystem sys;
    private final String value;
    private long version;
    private int phase;
    private CacheNode node;
    private long nodeRestarts;
    private List<Row> inline;
    private int inlineRounds;

    WriteBackWrite(CacheSystem sys, String key, String value) {
        super(Kind.WRITE, key, sys.membership());
        this.sys = sys;
        this.value = value;
        this.version = sys.versions().next();
    }

    @Override
    protected long doStep(long now) {
        Settings s = sys.settings();
        switch (phase) {
            case 0 -> {
                try {
                    node = sys.cluster().owner(key);
                    nodeRestarts = node.restarts();
                    if (!node.isUp()) {
                        throw new CacheUnavailableException(node.id() + " is down");
                    }
                    if (node.dirtyCount() >= s.maxDirty) {
                        if (s.backPressure == Settings.BackPressure.FLUSH_INLINE && inlineRounds < 3) {
                            inline = node.takeFlushBatch(s.flushBatch, s.orderedFlush, now);
                            if (!inline.isEmpty()) {
                                inlineRounds++;
                                sys.stats().inlineFlushes.incrementAndGet();
                                phase = 4;
                                return s.cacheRttMicros + sys.db().batchLatency(inline.size());
                            }
                        }
                        sys.stats().backPressureRejects.incrementAndGet();
                        finish(Outcome.refused("write-back buffer full on " + node.id()));
                        return s.cacheRttMicros;
                    }
                    Row row = new Row(key, value, version);
                    switch (sys.policy().durability()) {
                        case WAL -> {
                            node.walAppend(row);
                            phase = 1;
                            return s.cacheRttMicros + s.walAppendMicros;
                        }
                        case REPLICATED -> {
                            CacheNode replica = sys.cluster().replica(key);
                            if (replica == null) {
                                // Alone on the ring: an acknowledgement would rest on one copy.
                                throw new CacheUnavailableException("no second node for the copy");
                            }
                            replica.storeReplica(node.id(), row);
                            phase = 1;
                            return 2 * s.cacheRttMicros;
                        }
                        default -> {
                            node.writeDirty(key, value, version, s.ttlMicros, now);
                            acked();
                            return s.cacheRttMicros;
                        }
                    }
                } catch (CacheUnavailableException e) {
                    sys.stats().cacheErrors.incrementAndGet();
                    phase = 5;
                    return s.cacheRttMicros;
                }
            }
            case 1 -> {
                try {
                    if (sys.cluster().owner(key) != node) {
                        // The key moved while the log or the copy was written. Readers ask the new
                        // owner, so start over there. A node that is down keeps the record: it took
                        // the place of an older one, which may be an acknowledged write that only
                        // this log still has.
                        if (node.isUp()) {
                            node.wal().trim(key, version);
                        }
                        startOver();
                        return 0;
                    }
                    node.writeDirty(key, value, version, s.ttlMicros, now);
                    acked();
                } catch (CacheUnavailableException e) {
                    sys.stats().cacheErrors.incrementAndGet();
                    phase = 5;
                }
                return 0;
            }
            case 4 -> {
                try {
                    sys.db().writeBatch(inline);
                    sys.batchLanded(node, nodeRestarts, inline, now);
                } catch (DbException e) {
                    node.flushFailed(inline, now + s.retry.delay(1, sys.random()));
                    sys.stats().writeErrors.incrementAndGet();
                    finish(Outcome.failed("write-back buffer full and the inline flush failed: " + e.getMessage()));
                    return 0;
                }
                startOver();
                return 0;
            }
            case 5 -> {
                // The owner is unreachable: degrade to a synchronous database write.
                sys.stats().fallbackWrites.incrementAndGet();
                phase = 6;
                return sys.db().writeLatency();
            }
            default -> {
                try {
                    sys.db().write(key, value, version);
                } catch (DbException e) {
                    sys.stats().writeErrors.incrementAndGet();
                    finish(Outcome.failed(e.getMessage()));
                    return e.micros();
                }
                // The owner may hold an older copy (cached or dirty): drop it, now if it answers
                // (only the replica was unreachable), else when it does.
                try {
                    sys.cluster().owner(key).invalidate(key, version, s.tombstoneTtlMicros, now);
                    sys.dropCopies(key, version);
                } catch (CacheUnavailableException e) {
                    sys.queueInvalidation(key, version, now, 1);
                }
                sys.stats().writesAcked.incrementAndGet();
                finish(Outcome.written(version, "db-fallback"));
                return s.cacheRttMicros;
            }
        }
    }

    /** Back to step 1 as a new write: while this one waited, newer ones may have come and gone. */
    private void startOver() {
        version = sys.versions().next();
        phase = 0;
    }

    private void acked() {
        sys.stats().writesAcked.incrementAndGet();
        finish(Outcome.written(version, "cache-dirty"));
    }
}
