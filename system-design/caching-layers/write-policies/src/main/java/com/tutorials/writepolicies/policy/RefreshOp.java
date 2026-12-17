package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheUnavailableException;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.db.Row;
import com.tutorials.writepolicies.db.Timed;

/**
 * Refresh-ahead reload of one key: read the row and put it back with a fresh TTL before
 * the old entry expires, so readers of a hot key never wait for a miss.
 *
 * @author Animesh Kumar Dubey
 */
final class RefreshOp extends Operation {

    private final CacheSystem sys;
    private Row row;
    private int phase;

    RefreshOp(CacheSystem sys, String key) {
        super(Kind.REFRESH, key);
        this.sys = sys;
    }

    @Override
    protected long doStep(long now) {
        Settings s = sys.settings();
        if (phase == 0) {
            try {
                Timed<Row> r = sys.db().read(key);
                row = r.value();
                phase = 1;
                return r.micros();
            } catch (DbException e) {
                sys.refreshEnded(key);
                finish(Outcome.failed(e.getMessage()));
                return e.micros();
            }
        }
        try {
            sys.cluster().owner(key).setIfNewer(key, row.value(), row.version(), s.ttlMicros, now);
            sys.stats().refreshes.incrementAndGet();
        } catch (CacheUnavailableException e) {
            sys.stats().cacheErrors.incrementAndGet();
        }
        sys.refreshEnded(key);
        finish(Outcome.read(row.value(), row.version(), "refresh"));
        return s.cacheRttMicros;
    }
}
