package com.tutorials.controlplane.support;

import java.util.HashMap;
import java.util.Map;

/**
 * A token bucket per name: one second of requests at once, then the rate. The rate comes with
 * every call, so a new limit in the settings counts from the next request on.
 *
 * @author Animesh Kumar Dubey
 */
public final class Buckets {

    private static final class Bucket {
        private double tokens;
        private long at;
    }

    private final TimeSource clock;
    private final Map<String, Bucket> buckets = new HashMap<>();

    /**
     * Creates the buckets.
     *
     * @param clock tells how much has been refilled
     */
    public Buckets(TimeSource clock) {
        this.clock = clock;
    }

    /**
     * Takes one token.
     *
     * @param name      whose bucket; names must come from checked identities, or the map grows without end
     * @param perSecond the rate, and also the size of the bucket
     * @return false if the bucket is empty
     */
    public synchronized boolean take(String name, int perSecond) {
        long now = clock.nowMs();
        Bucket b = buckets.get(name);
        if (b == null) {
            b = new Bucket();
            b.tokens = perSecond;
            buckets.put(name, b);
        } else {
            // max(0, ...): a wall clock can be set back, and nobody should pay for that.
            b.tokens = Math.min(perSecond, b.tokens + Math.max(0, now - b.at) * perSecond / 1000.0);
        }
        b.at = now;
        if (b.tokens < 1) {
            return false;
        }
        b.tokens--;
        return true;
    }
}
