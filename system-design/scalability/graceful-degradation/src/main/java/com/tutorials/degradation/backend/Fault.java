package com.tutorials.degradation.backend;

import com.tutorials.degradation.model.Dependency;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One injected fault: for a time window, a dependency in one region (or all), optionally on
 * one database shard only, gets slower, fails a share of its calls, or hangs.
 *
 * @param region          region, or null for every region
 * @param dependency      the dependency
 * @param shard           database shard, or -1 for every shard
 * @param fromMicros      start (inclusive)
 * @param toMicros        end (exclusive)
 * @param addLatencyMicros extra latency on every call
 * @param errorRate       share of calls that fail fast (0 to 1)
 * @param hang            true: calls never answer (the caller's timeout is all that saves it)
 * @author Animesh Kumar Dubey
 */
public record Fault(String region, Dependency dependency, int shard, long fromMicros, long toMicros,
                    long addLatencyMicros, double errorRate, boolean hang) {

    /**
     * @param region region or null
     * @param d      dependency
     * @param fromS  start in seconds
     * @param toS    end in seconds
     * @return a fault where every call hangs
     */
    public static Fault hang(String region, Dependency d, double fromS, double toS) {
        return new Fault(region, d, -1, micros(fromS), micros(toS), 0, 0, true);
    }

    /**
     * @param region    region or null
     * @param d         dependency
     * @param fromS     start in seconds
     * @param toS       end in seconds
     * @param errorRate share of calls that fail
     * @return a fault where calls fail fast
     */
    public static Fault errors(String region, Dependency d, double fromS, double toS, double errorRate) {
        return new Fault(region, d, -1, micros(fromS), micros(toS), 0, errorRate, false);
    }

    /**
     * @param region region or null
     * @param d      dependency
     * @param shard  shard or -1
     * @param fromS  start in seconds
     * @param toS    end in seconds
     * @param addMs  extra latency in milliseconds
     * @return a fault where calls get slower
     */
    public static Fault slow(String region, Dependency d, int shard, double fromS, double toS, double addMs) {
        return new Fault(region, d, shard, micros(fromS), micros(toS), Math.round(addMs * 1000), 0, false);
    }

    private static long micros(double seconds) {
        return Math.round(seconds * 1e6);
    }

    /**
     * @param r     region
     * @param d     dependency
     * @param s     shard
     * @param now   time
     * @return true if this fault applies to that call
     */
    public boolean matches(String r, Dependency d, int s, long now) {
        return d == dependency && (region == null || region.equals(r)) && (shard < 0 || shard == s)
                && now >= fromMicros && now < toMicros;
    }

    /** @return a JSON-ready description */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("region", region == null ? "all" : region);
        m.put("dependency", dependency.label());
        if (shard >= 0) {
            m.put("shard", shard);
        }
        m.put("fromS", fromMicros / 1e6);
        m.put("toS", toMicros / 1e6);
        if (hang) {
            m.put("mode", "hang");
        } else if (errorRate > 0) {
            m.put("mode", "errors");
            m.put("errorRate", errorRate);
        } else {
            m.put("mode", "slow");
            m.put("addMs", addLatencyMicros / 1000.0);
        }
        return m;
    }
}
