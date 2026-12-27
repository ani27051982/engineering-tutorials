package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheUnavailableException;

/**
 * Retry of an invalidation whose first attempt failed: tombstone the key at the version
 * of the write that could not update the cache. Until it succeeds the old value may be
 * served; the queue and the back-off bound that window, the TTL bounds it if the node never
 * answers.
 *
 * @author Animesh Kumar Dubey
 */
final class InvalidateOp extends Operation {

    private final CacheSystem sys;
    private final long version;
    private final int attempt;

    InvalidateOp(CacheSystem sys, String key, long version, int attempt) {
        super(Kind.INVALIDATE, key, sys.membership());
        this.sys = sys;
        this.version = version;
        this.attempt = attempt;
    }

    @Override
    protected long doStep(long now) {
        Settings s = sys.settings();
        try {
            sys.cluster().owner(key).invalidate(key, version, s.tombstoneTtlMicros, now);
            sys.dropCopies(key, version);
            sys.stats().invalidationsRepaired.incrementAndGet();
            finish(Outcome.written(version, "invalidated"));
        } catch (CacheUnavailableException e) {
            sys.queueInvalidation(key, version, now, attempt + 1);
            finish(Outcome.failed(e.getMessage()));
        }
        return s.cacheRttMicros;
    }
}
