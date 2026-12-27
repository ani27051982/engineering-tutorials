package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.cache.CacheNode.LeaseResult;
import com.tutorials.writepolicies.cache.CacheUnavailableException;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.db.Row;
import com.tutorials.writepolicies.db.Timed;

/**
 * Cache-aside read: the application asks the cache, and on a miss reads the database and
 * puts the row into the cache itself.
 *
 * <pre>
 *   step 1  cache.get(key)            hit: done
 *   step 2  db.read(key)              the row as committed now
 *   step 3  cache.set(key, row)       plain set | set if newer | set with lease
 * </pre>
 * The window between steps 2 and 3 is the cache-aside race: if a writer commits and
 * invalidates in between, step 3 puts the old row back and it stays until its TTL.
 * {@link Policy.ReadPath#ASIDE_VERSIONED} closes it with a compare-and-set on the version
 * (the writer left a newer tombstone); {@link Policy.ReadPath#ASIDE_LEASES} with a lease
 * the writer's delete cancelled. Leases also make concurrent misses of one key wait for
 * the first reader instead of all reading the database.
 *
 * @author Animesh Kumar Dubey
 */
final class AsideRead extends Operation {

    private final CacheSystem sys;
    private final Policy.ReadPath path;
    private int phase;
    private CacheNode missNode;
    private long missNodeRestarts;
    private Row row;
    private long token;
    private int waits;
    private boolean skipFill;

    AsideRead(CacheSystem sys, String key) {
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
                    missNode = node;
                    missNodeRestarts = node.restarts();
                    if (path == Policy.ReadPath.ASIDE_LEASES) {
                        LeaseResult r = node.getOrLease(key, now, s.leaseMicros);
                        if (r instanceof LeaseResult.Hit hit) {
                            hit(hit.entry());
                        } else if (r instanceof LeaseResult.Granted g) {
                            token = g.token();
                            phase = 1;
                        } else {
                            waits++;
                            sys.stats().waits.incrementAndGet();
                            if (waits > s.maxWaits) {
                                skipFill = true;
                                phase = 1;
                            }
                            return s.cacheRttMicros + s.waitMicros;
                        }
                        return s.cacheRttMicros;
                    }
                    CacheNode.Entry e = node.get(key, now);
                    if (e != null) {
                        hit(e);
                    } else {
                        phase = 1;
                    }
                } catch (CacheUnavailableException e) {
                    sys.stats().cacheErrors.incrementAndGet();
                    skipFill = true;
                    phase = 1;
                }
                return s.cacheRttMicros;
            }
            case 1 -> {
                try {
                    Timed<Row> r = sys.db().read(key);
                    row = r.value();
                    if (skipFill) {
                        sys.stats().dbFallbackReads.incrementAndGet();
                        finish(Outcome.read(row.value(), row.version(), "db-fallback"));
                    } else {
                        phase = 2;
                    }
                    return r.micros();
                } catch (DbException e) {
                    if (path == Policy.ReadPath.ASIDE_LEASES && !skipFill) {
                        missNode.releaseLease(key, token);
                    }
                    sys.stats().readErrors.incrementAndGet();
                    finish(Outcome.failed(e.getMessage()));
                    return e.micros();
                }
            }
            default -> {
                try {
                    if (path == Policy.ReadPath.ASIDE) {
                        sys.cluster().owner(key).set(key, row.value(), row.version(), s.ttlMicros, now);
                    } else if (sys.stillServes(missNode, missNodeRestarts, key)) {
                        // Only the node that saw the miss can judge the fill: it holds the lease,
                        // or the tombstone of a write that happened meanwhile.
                        if (path == Policy.ReadPath.ASIDE_VERSIONED) {
                            missNode.setIfNewer(key, row.value(), row.version(), s.ttlMicros, now);
                        } else {
                            missNode.setWithLease(key, row.value(), row.version(), token, s.ttlMicros, now);
                        }
                    }
                } catch (CacheUnavailableException e) {
                    sys.stats().cacheErrors.incrementAndGet();
                }
                sys.stats().dbLoads.incrementAndGet();
                finish(Outcome.read(row.value(), row.version(), "db"));
                return s.cacheRttMicros;
            }
        }
    }

    private void hit(CacheNode.Entry e) {
        sys.stats().cacheHits.incrementAndGet();
        finish(Outcome.read(e.value(), e.version(), waits > 0 ? "cache-wait" : "cache"));
    }
}
