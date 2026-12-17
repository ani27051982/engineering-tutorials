package com.tutorials.writepolicies.policy;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Hands out write versions: strictly increasing across the deployment, like a hybrid
 * logical clock or a timestamp oracle would. A write gets its version when it starts, so
 * every copy of an item (database, cache, write-back buffer, log, replica) can be compared
 * with every other: the cache can refuse an older value, the database can ignore a late
 * flush.
 *
 * @author Animesh Kumar Dubey
 */
public final class Versions {

    private final AtomicLong last = new AtomicLong();

    /** @return the next version */
    public long next() {
        return last.incrementAndGet();
    }

    /** @return the last version handed out */
    public long last() {
        return last.get();
    }
}
