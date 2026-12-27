package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.cache.CacheUnavailableException;
import com.tutorials.writepolicies.db.DbException;

/**
 * A write that commits to the database first and then fixes up the cache: cache-aside
 * (delete, or the naive set), versioned cache-aside and write-around (a tombstone),
 * write-through and refresh-ahead (update the cached value).
 *
 * <pre>
 *   step 1  wait for the commit
 *   step 2  db.write(key, value, version)          visible from now on
 *   step 3  cache: set | delete | invalidate(v) | setIfNewer(v)
 * </pre>
 * When the database refuses the row because it already has a newer one, step 3 invalidates
 * instead of storing the older value.
 *
 * <p>The database is the source of truth, so a failure in step 3 does not fail the write.
 * But it leaves the old value cached: the write-through "database ok, cache failed"
 * partial failure. The mitigation is to queue an invalidation and retry it with a jittered
 * back-off until a node accepts it ({@link Settings#repairFailedCacheUpdates}); the TTL is
 * the last line of defence.
 *
 * @author Animesh Kumar Dubey
 */
final class DbFirstWrite extends Operation {

    private final CacheSystem sys;
    private final String value;
    private final long version;
    private int phase;
    private boolean overtaken;

    DbFirstWrite(CacheSystem sys, String key, String value) {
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
                phase = 1;
                return sys.db().writeLatency();
            }
            case 1 -> {
                try {
                    // False: the database already has a newer version and ignored this one.
                    overtaken = !sys.db().write(key, value, version);
                } catch (DbException e) {
                    sys.stats().writeErrors.incrementAndGet();
                    finish(Outcome.failed(e.getMessage()));
                    return e.micros();
                }
                if (sys.policy().write() == Policy.WritePath.NONE) {
                    sys.stats().writesAcked.incrementAndGet();
                    finish(Outcome.written(version, "db"));
                    return 0;
                }
                phase = 2;
                return 0;
            }
            default -> {
                Policy.WritePath path = sys.policy().write();
                if (path == Policy.WritePath.UPDATE_AFTER_WRITE && overtaken) {
                    // The newer entry may be gone from the cache (evicted, or its node was lost),
                    // so nothing there would refuse this older value: never put it in.
                    path = Policy.WritePath.INVALIDATE;
                }
                String source;
                try {
                    CacheNode node = sys.cluster().owner(key);
                    switch (path) {
                        case SET_AFTER_WRITE -> node.set(key, value, version, s.ttlMicros, now);
                        case DELETE_AFTER_WRITE -> node.delete(key);
                        case INVALIDATE -> node.invalidate(key, version, s.tombstoneTtlMicros, now);
                        default -> node.setIfNewer(key, value, version, s.ttlMicros, now);
                    }
                    source = switch (path) {
                        case DELETE_AFTER_WRITE -> "db+delete";
                        case INVALIDATE -> "db+tombstone";
                        default -> "db+cache";
                    };
                } catch (CacheUnavailableException e) {
                    sys.stats().cacheErrors.incrementAndGet();
                    if (s.repairFailedCacheUpdates) {
                        sys.queueInvalidation(key, version, now, 1);
                    }
                    source = "db, cache failed";
                }
                sys.stats().writesAcked.incrementAndGet();
                finish(Outcome.written(version, source));
                return s.cacheRttMicros;
            }
        }
    }

    /** @return the version this write carries */
    long version() {
        return version;
    }
}
