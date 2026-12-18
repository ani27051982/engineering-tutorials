package com.tutorials.degradation.core;

import com.tutorials.degradation.model.Dependency;
import java.util.Map;
import java.util.TreeMap;

/**
 * Kill switches: an operator turns a dependency off for one region or everywhere, and the
 * page treats it exactly like a dependency that failed, using its fallback without calling
 * it. {@code cart} off puts the region in read-only mode. Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class FeatureFlags {

    private final Map<String, Boolean> flags = new TreeMap<>();

    /**
     * @param d       dependency
     * @param region  region, or null for every region
     * @param enabled false to switch it off
     */
    public synchronized void set(Dependency d, String region, boolean enabled) {
        flags.put(region == null ? d.label() : d.label() + "@" + region, enabled);
    }

    /** Clears every switch. */
    public synchronized void clear() {
        flags.clear();
    }

    /**
     * @param d      dependency
     * @param region region
     * @return false if switched off for the region or everywhere (a region setting wins)
     */
    public synchronized boolean enabled(Dependency d, String region) {
        Boolean r = flags.get(d.label() + "@" + region);
        if (r != null) {
            return r;
        }
        return flags.getOrDefault(d.label(), true);
    }

    /** @return every switch that has been set, by key */
    public synchronized Map<String, Boolean> snapshot() {
        return new TreeMap<>(flags);
    }
}
