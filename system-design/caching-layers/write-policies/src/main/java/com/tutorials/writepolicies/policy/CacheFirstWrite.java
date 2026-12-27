package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheUnavailableException;
import com.tutorials.writepolicies.db.DbException;

/**
 * The wrong order for write-through, kept to show its anomaly: update the cache, then
 * the database. If the database refuses the write, the caller gets an error but every
 * reader is already being served the value that was never stored (a dirty read), until
 * the entry is evicted or expires and the old value "comes back".
 *
 * @author Animesh Kumar Dubey
 */
final class CacheFirstWrite extends Operation {

    private final CacheSystem sys;
    private final String value;
    private final long version;
    private int phase;

    CacheFirstWrite(CacheSystem sys, String key, String value) {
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
                    sys.cluster().owner(key).set(key, value, version, s.ttlMicros, now);
                } catch (CacheUnavailableException e) {
                    sys.stats().cacheErrors.incrementAndGet();
                }
                phase = 1;
                return s.cacheRttMicros;
            }
            case 1 -> {
                phase = 2;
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
                sys.stats().writesAcked.incrementAndGet();
                finish(Outcome.written(version, "cache+db"));
                return 0;
            }
        }
    }
}
