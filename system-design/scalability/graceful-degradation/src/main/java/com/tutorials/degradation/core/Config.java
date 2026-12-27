package com.tutorials.degradation.core;

import com.tutorials.degradation.model.Dependency;
import java.util.EnumMap;
import java.util.Map;

/**
 * Every setting of the page service, with the defaults the simulation and the README use.
 * Times are in microseconds. Fields are public and mutable so scenarios can change one
 * thing at a time; {@link #copy()} before changing a shared instance.
 *
 * @author Animesh Kumar Dubey
 */
public final class Config {

    /** Seed of every random choice (latencies, faults, workload). */
    public long seed = 42;
    /** End-to-end page budget, from arrival (queueing included) to response. */
    public long budgetMicros = 200_000;
    /** Budget kept back for assembling the response after the calls. */
    public long reserveMicros = 5_000;
    /** CPU time of the page itself (parsing, assembly, serialisation). */
    public long overheadMicros = 2_000;
    /** Per-dependency latency, timeout, database cost and staleness bound. */
    public Map<Dependency, DependencySpec> specs = new EnumMap<>(Dependency.class);

    /** False: all or nothing, any missing component fails the page (the naive design). */
    public boolean fallbacks = true;
    /** False: calls run one after another (their latencies add up). */
    public boolean parallelCalls = true;
    /** False: every call may use the whole remaining budget instead of its own timeout. */
    public boolean perCallTimeouts = true;
    /**
     * True: a request whose budget has run out while it queued, or that cannot get CPU
     * before its deadline, is failed at once without doing any work (a fast 503).
     */
    public boolean deadlineCheckBeforeStart = true;
    /** How recommendations are replaced. */
    public RecsFallback recsFallback = RecsFallback.STATIC_TOP_SELLERS;
    /** Database work of the aggregate top-sellers query (only with {@link RecsFallback#DB_TOP_SELLERS}). */
    public double dbFallbackUnits = 8.0;
    /** Latency of that query on an idle database. */
    public long dbFallbackMicros = 15_000;
    /**
     * True: a fallback that does work of its own (the database top-sellers query) gets only
     * the page's remaining budget. False is the classic bug: fallback code runs rarely, so
     * nobody gave it a timeout.
     */
    public boolean fallbackRespectsDeadline = true;
    /** Page-tier CPU units per page before any dependency (routing, catalogue rendering). */
    public double pageCpuUnits = 1.0;
    /** Bug switch: serving a stale value writes it back with a fresh timestamp. */
    public boolean refreshCacheOnFallback = false;
    /** True: the static catalogue snapshot exists (used at level 3 and as the last catalogue fallback). */
    public boolean staticSnapshot = true;
    /** Age of the static snapshot at time 0 (it is rebuilt nightly). */
    public long snapshotAgeMicros = 6L * 3_600_000_000L;
    /** How often the snapshot is rebuilt (a very large value: the nightly job has stopped). */
    public long snapshotRebuildMicros = 24L * 3_600_000_000L;
    /** How old the snapshot may be and still be served: what catches a rebuild that stopped. */
    public long snapshotBoundMicros = 24L * 3_600_000_000L;
    /** Entries per (region, dependency) in the last-known-good cache. */
    public int cacheCapacity = 4_000;
    /** Cached stock at or above this shows "in stock"; below it, "limited, confirmed at checkout". */
    public int inventorySafeThreshold = 10;
    /** Product-database shards per region (SKU hash mod shards). */
    public int shards = 4;

    /** Checkout reads the live price and refuses if it differs from the price the page showed. */
    public boolean revalidateAtCheckout = true;
    /** Checkout takes stock with a conditional decrement instead of trusting the page. */
    public boolean recheckStockAtCheckout = true;

    /** Circuit breakers on or off. */
    public boolean breakers = true;
    /** What one breaker covers. */
    public Granularity breakerGranularity = Granularity.SHARD;
    /** Breaker window: this many buckets. */
    public int breakerBuckets = 10;
    /** Breaker window: bucket width. */
    public long breakerBucketMicros = 1_000_000;
    /** Calls needed in the window before the breaker may open. */
    public int breakerMinCalls = 20;
    /** Failure (error or timeout) rate that opens the breaker. */
    public double breakerFailureRate = 0.5;
    /** How long an open breaker stays open before letting probes through. */
    public long breakerOpenMicros = 5_000_000;
    /** Probes in half-open; all must succeed to close. */
    public int breakerProbes = 3;

    /** Automatic brownout levels on or off. */
    public boolean brownout = true;
    /** True: one controller per region; false: one for the whole fleet. */
    public boolean brownoutPerRegion = true;
    /** False: the naive controller (one threshold, one window, no dwell): it flaps. */
    public boolean hysteresis = true;
    /** Step up when the page error rate in a window is above this ... */
    public double upErrorRate = 0.02;
    /** ... or the window's p95 is above this fraction of the budget ... */
    public double upP95Fraction = 0.8;
    /** ... for this many windows in a row. */
    public int upWindows = 1;
    /** Step down only when the error rate is below this ... */
    public double downErrorRate = 0.005;
    /** ... and the p95 below this fraction of the budget ... */
    public double downP95Fraction = 0.5;
    /** ... for this many windows in a row ... */
    public int downWindows = 5;
    /** ... and at least this long after the last change. */
    public long baseDwellMicros = 5_000_000;
    /** Step down only if the page tier's predicted load at the lower level stays below this. */
    public double downLoadFraction = 0.8;
    /** The dwell doubles after a flap (a step up soon after a step down), up to this. */
    public long maxDwellMicros = 60_000_000;
    /** A step up within this long of a step down counts as a flap. */
    public long flapWindowMicros = 30_000_000;

    /** Threads that handle HTTP requests; a request that finds them all busy waits. */
    public int httpWorkers = 32;

    /** Brownout window and write-path probe interval. */
    public long tickMicros = 1_000_000;
    /** Failed probes before the write path counts as down. */
    public int writeDownProbes = 2;
    /** Good probes before it counts as up again. */
    public int writeUpProbes = 3;

    /** @return the defaults used by the simulation and the worked examples */
    public static Config defaults() {
        Config c = new Config();
        long ms = 1_000;
        long hour = 3_600_000_000L;
        c.specs.put(Dependency.CATALOGUE, new DependencySpec(80 * ms, 8 * ms, 0.4, 1.0, 0.2, hour));
        c.specs.put(Dependency.PRICE, new DependencySpec(60 * ms, 6 * ms, 0.4, 0, 0.1, 10 * 60_000_000L));
        c.specs.put(Dependency.INVENTORY, new DependencySpec(60 * ms, 7 * ms, 0.4, 1.0, 0.1, 2 * 60_000_000L));
        c.specs.put(Dependency.REVIEWS, new DependencySpec(80 * ms, 20 * ms, 0.5, 0, 0.4, hour));
        c.specs.put(Dependency.RECOMMENDATIONS, new DependencySpec(100 * ms, 35 * ms, 0.5, 0, 1.2, 0));
        c.specs.put(Dependency.PERSONALISATION, new DependencySpec(80 * ms, 25 * ms, 0.5, 0, 0.8, 0));
        c.specs.put(Dependency.ADS, new DependencySpec(80 * ms, 30 * ms, 0.5, 0, 0.8, 0));
        c.specs.put(Dependency.SHIPPING, new DependencySpec(60 * ms, 12 * ms, 0.4, 0, 0.2, 0));
        c.specs.put(Dependency.CART, new DependencySpec(50 * ms, 5 * ms, 0.4, 0, 0, 0));
        return c;
    }

    /** @return the naive design: no fallbacks, no breakers, no brownout, one long timeout */
    public static Config allOrNothing() {
        Config c = defaults();
        c.fallbacks = false;
        c.breakers = false;
        c.brownout = false;
        c.staticSnapshot = false;
        c.budgetMicros = 2_000_000;
        c.perCallTimeouts = false;
        return c;
    }

    /** @return a deep enough copy to change any field */
    public Config copy() {
        Config c = new Config();
        for (java.lang.reflect.Field f : Config.class.getFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            try {
                f.set(c, f.get(this));
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        c.specs = new EnumMap<>(specs);
        return c;
    }

    /**
     * @param d a dependency
     * @return its spec
     */
    public DependencySpec spec(Dependency d) {
        DependencySpec s = specs.get(d);
        if (s == null) {
            throw new IllegalStateException("no spec for " + d);
        }
        return s;
    }
}
