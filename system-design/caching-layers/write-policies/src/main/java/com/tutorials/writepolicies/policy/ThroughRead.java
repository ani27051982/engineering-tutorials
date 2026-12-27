package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.cache.CacheUnavailableException;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.db.Row;
import com.tutorials.writepolicies.db.Timed;

/**
 * Read-through: the application only talks to the cache; on a miss the cache tier loads
 * the row itself. Used by read-through, write-through, refresh-ahead and write-back.
 *
 * <pre>
 *   step 1  get(key)                  hit: done (refresh-ahead: if old, queue a reload)
 *           miss: become the key's loader, or wait for the loader in flight
 *   step 2  db.read(key)              (the loader only)
 *   step 3  setIfNewer(key, row)      a write that happened meanwhile left something newer
 * </pre>
 * Single-flight loading means a hot key that expires causes one database read, not one
 * per concurrent reader. Write-back reads also look in the node's dirty buffer, which
 * holds the newest acknowledged value until it is flushed.
 *
 * @author Animesh Kumar Dubey
 */
final class ThroughRead extends Operation {

    private final CacheSystem sys;
    private final Policy.ReadPath path;
    private int phase;
    private CacheNode loadNode;
    private long loadNodeRestarts;
    private Row row;
    private int waits;
    private boolean direct;

    ThroughRead(CacheSystem sys, String key) {
        super(Kind.READ, key, sys.membership());
        this.sys = sys;
        this.path = sys.policy().read();
    }

    @Override
    protected long doStep(long now) {
        Settings s = sys.settings();
        switch (phase) {
            case 0 -> {
                try {
                    CacheNode node = sys.cluster().owner(key);
                    loadNode = node;
                    loadNodeRestarts = node.restarts();
                    CacheNode.Entry e = path == Policy.ReadPath.WRITE_BACK
                            ? node.getIncludingDirty(key, now) : node.get(key, now);
                    if (e != null) {
                        if (path == Policy.ReadPath.THROUGH_REFRESH_AHEAD
                                && now - e.storedAt() >= s.refreshAheadFactor * (e.expiresAt() - e.storedAt())) {
                            sys.requestRefresh(key);
                        }
                        hit(e);
                        return s.cacheRttMicros;
                    }
                    if (node.tryStartLoad(key, now, s.loadTimeoutMicros)) {
                        phase = 1;
                        return s.cacheRttMicros;
                    }
                    waits++;
                    sys.stats().waits.incrementAndGet();
                    phase = 3;
                    return s.cacheRttMicros + s.waitMicros;
                } catch (CacheUnavailableException e) {
                    sys.stats().cacheErrors.incrementAndGet();
                    direct = true;
                    phase = 1;
                    return s.cacheRttMicros;
                }
            }
            case 1 -> {
                try {
                    Timed<Row> r = sys.db().read(key);
                    row = r.value();
                    if (direct) {
                        sys.stats().dbFallbackReads.incrementAndGet();
                        finish(Outcome.read(row.value(), row.version(), "db-fallback"));
                    } else {
                        phase = 2;
                    }
                    return r.micros();
                } catch (DbException e) {
                    if (!direct) {
                        loadNode.endLoad(key);
                    }
                    sys.stats().readErrors.incrementAndGet();
                    finish(Outcome.failed(e.getMessage()));
                    return e.micros();
                }
            }
            case 2 -> {
                try {
                    // Fill only if the node still owns the key and did not restart meanwhile: another
                    // node (or an emptied one) does not hold the tombstone that would refuse an old row.
                    if (sys.stillServes(loadNode, loadNodeRestarts, key)) {
                        loadNode.setIfNewer(key, row.value(), row.version(), s.ttlMicros, now);
                    }
                } catch (CacheUnavailableException e) {
                    sys.stats().cacheErrors.incrementAndGet();
                } finally {
                    loadNode.endLoad(key);
                }
                sys.stats().dbLoads.incrementAndGet();
                finish(Outcome.read(row.value(), row.version(), "db"));
                return 0;
            }
            default -> {
                // Waiting for another reader's load of the same key.
                try {
                    if (loadNode.loading(key)) {
                        if (++waits > s.maxWaits) {
                            direct = true;
                            phase = 1;
                            return 0;
                        }
                        sys.stats().waits.incrementAndGet();
                        return s.waitMicros;
                    }
                    CacheNode.Entry e = path == Policy.ReadPath.WRITE_BACK
                            ? loadNode.getIncludingDirty(key, now) : loadNode.get(key, now);
                    if (e != null) {
                        hit(e);
                        return 0;
                    }
                    phase = 0; // the load failed or was refused: start over
                    return 0;
                } catch (CacheUnavailableException e) {
                    sys.stats().cacheErrors.incrementAndGet();
                    direct = true;
                    phase = 1;
                    return 0;
                }
            }
        }
    }

    private void hit(CacheNode.Entry e) {
        sys.stats().cacheHits.incrementAndGet();
        finish(Outcome.read(e.value(), e.version(), waits > 0 ? "cache-wait" : "cache"));
    }
}
