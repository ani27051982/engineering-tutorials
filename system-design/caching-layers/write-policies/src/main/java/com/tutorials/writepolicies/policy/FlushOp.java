package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.cache.CacheUnavailableException;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.db.Row;
import java.util.List;

/**
 * Background write-back flush of one node: take up to a batch of dirty records (evicted
 * ones first), commit them to the database in one transaction, then forget them (and
 * their log records and replica copies). A failed batch goes back to the buffer with a
 * jittered back-off; a newer write to one of its keys meanwhile wins.
 *
 * @author Animesh Kumar Dubey
 */
final class FlushOp extends Operation {

    private final CacheSystem sys;
    private final CacheNode node;
    private long nodeRestarts;
    private List<Row> batch;
    private int phase;

    FlushOp(CacheSystem sys, CacheNode node) {
        super(Kind.FLUSH, null, sys.membership());
        this.sys = sys;
        this.node = node;
    }

    @Override
    protected long doStep(long now) {
        Settings s = sys.settings();
        if (phase == 0) {
            try {
                nodeRestarts = node.restarts();
                batch = node.takeFlushBatch(s.flushBatch, s.orderedFlush, now);
            } catch (CacheUnavailableException e) {
                batch = List.of();
            }
            if (batch.isEmpty()) {
                sys.flushEnded(node, true);
                finish(Outcome.written(0, "flush"));
                return 0;
            }
            phase = 1;
            return sys.db().batchLatency(batch.size());
        }
        // The batch was sent; it lands now, even if the node crashed meanwhile.
        boolean ok;
        try {
            sys.db().writeBatch(batch);
            sys.batchLanded(node, nodeRestarts, batch, now);
            sys.stats().flushes.incrementAndGet();
            ok = true;
        } catch (DbException e) {
            sys.stats().flushFailures.incrementAndGet();
            node.flushFailed(batch, now + s.retry.delay(sys.flushFailuresInARow(node) + 1, sys.random()));
            ok = false;
        }
        sys.flushEnded(node, ok);
        finish(Outcome.written(batch.size(), ok ? "flush" : "flush-failed"));
        return 0;
    }

    /** @return the rows of this flush (after its first step) */
    List<Row> batch() {
        return batch;
    }
}
