package com.tutorials.degradation.core;

import com.tutorials.degradation.model.Dependency;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One breaker per key, created on first use. The key decides the blast radius: with
 * {@link Granularity#SHARD} a slow product-database shard in one region opens only the
 * breakers of that shard, and SKUs on the other shards keep their live data.
 *
 * @author Animesh Kumar Dubey
 */
public final class BreakerRegistry {

    private final Config cfg;
    private final Breaker.Listener listener;
    private final Map<String, Breaker> breakers = new TreeMap<>();

    /**
     * @param cfg      settings (granularity and thresholds)
     * @param listener state-change listener (may be null)
     */
    public BreakerRegistry(Config cfg, Breaker.Listener listener) {
        this.cfg = cfg;
        this.listener = listener;
    }

    /**
     * @param d      dependency
     * @param region region
     * @param shard  database shard of the SKU
     * @return the breaker key at the configured granularity
     */
    public String key(Dependency d, String region, int shard) {
        return switch (cfg.breakerGranularity) {
            case GLOBAL -> d.label();
            case REGION -> d.label() + "@" + region;
            case SHARD -> d.sharded() ? d.label() + "@" + region + "/" + shard : d.label() + "@" + region;
        };
    }

    /**
     * @param key a key from {@link #key}
     * @return its breaker
     */
    public synchronized Breaker get(String key) {
        return breakers.computeIfAbsent(key, k -> new Breaker(k, cfg, listener));
    }

    /** @return every breaker created so far, by key */
    public synchronized List<Breaker> all() {
        return new ArrayList<>(breakers.values());
    }

    /** @return total opens over all breakers */
    public synchronized long opens() {
        long n = 0;
        for (Breaker b : breakers.values()) {
            n += b.opens();
        }
        return n;
    }
}
