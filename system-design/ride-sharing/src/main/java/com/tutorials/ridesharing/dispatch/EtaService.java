package com.tutorials.ridesharing.dispatch;

import com.tutorials.ridesharing.geo.Distance;
import com.tutorials.ridesharing.geo.GeoPoint;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pickup ETAs from a cached road-graph estimate, with a fallback when routing fails.
 *
 * <p>Order of preference for "how long from this driver to that pickup":
 * <ol>
 *   <li><b>CACHED</b>: the pickup cell's Dijkstra tree is in the cache and younger than
 *       {@code ttl} (traffic changes, so trees expire). One tree answers every candidate
 *       driver, and riders at a stadium share a cell, so the hit rate in a crowd is high.</li>
 *   <li><b>ROUTED</b>: a cache miss asks the router ({@link RoadGraph#secondsTo}) and caches
 *       the tree (least recently used entries are evicted beyond {@code maxEntries}).</li>
 *   <li><b>STALE_CACHE</b>: the router failed, but an expired tree younger than
 *       {@code maxStale} is still there: yesterday's traffic is a better guess than none.</li>
 *   <li><b>FALLBACK</b>: no usable tree, or the pickup is off the graph: the straight-line
 *       estimate ({@link EtaEstimator}, detour factor and city speed).</li>
 * </ol>
 * A circuit breaker stops calling a router that failed {@code breakerThreshold} times in a
 * row for {@code breakerCooldown}, so a dead routing service costs one fast fallback per
 * request instead of a timeout per request (no retry storm on the router).
 *
 * @author Animesh Kumar Dubey
 */
public final class EtaService {

    /** Where an ETA came from. */
    public enum Source {
        /** A fresh cached tree. */
        CACHED,
        /** A tree computed now. */
        ROUTED,
        /** An expired tree, served because the router failed. */
        STALE_CACHE,
        /** The straight-line estimate. */
        FALLBACK
    }

    /**
     * An ETA.
     *
     * @param seconds driving time
     * @param source  how it was computed
     */
    public record Eta(long seconds, Source source) {
    }

    private record Tree(int[] seconds, Instant computedAt) {
    }

    private final RoadGraph graph;
    private final EtaEstimator fallback;
    private final Clock clock;
    private final Duration ttl;
    private final Duration maxStale;
    private final int breakerThreshold;
    private final Duration breakerCooldown;
    private final LinkedHashMap<Integer, Tree> cache;
    private boolean routerDown;
    private int consecutiveFailures;
    private Instant openUntil = Instant.MIN;
    private final long[] counts = new long[Source.values().length];
    private long routerCalls;
    private long routerFailures;
    private long breakerOpens;

    /**
     * @param graph            the road graph (the "router")
     * @param fallback         straight-line estimate
     * @param clock            injected clock (cache age, breaker)
     * @param ttl              how long a tree is fresh
     * @param maxStale         how old a tree may be when served during a router failure
     * @param maxEntries       trees kept
     * @param breakerThreshold consecutive router failures that open the breaker
     * @param breakerCooldown  how long it stays open
     */
    public EtaService(RoadGraph graph, EtaEstimator fallback, Clock clock, Duration ttl, Duration maxStale,
                      int maxEntries, int breakerThreshold, Duration breakerCooldown) {
        if (maxEntries < 1 || breakerThreshold < 1) {
            throw new IllegalArgumentException("maxEntries and breakerThreshold must be >= 1");
        }
        this.graph = graph;
        this.fallback = fallback;
        this.clock = clock;
        this.ttl = ttl;
        this.maxStale = maxStale;
        this.breakerThreshold = breakerThreshold;
        this.breakerCooldown = breakerCooldown;
        this.cache = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, Tree> eldest) {
                return size() > maxEntries;
            }
        };
    }

    /**
     * Driving time from a driver to a pickup.
     *
     * @param from the driver
     * @param to   the pickup
     * @return the ETA and its source
     */
    public synchronized Eta eta(GeoPoint from, GeoPoint to) {
        int dest = graph.cellOf(to);
        int origin = graph.cellOf(from);
        if (dest < 0 || origin < 0) {
            return count(new Eta(fallback.etaSeconds(Distance.metres(from, to)), Source.FALLBACK));
        }
        Instant now = clock.instant();
        Tree tree = cache.get(dest);
        Source source;
        if (tree != null && age(tree, now).compareTo(ttl) < 0) {
            source = Source.CACHED;
        } else {
            Tree routed = route(dest, now);
            if (routed != null) {
                tree = routed;
                source = Source.ROUTED;
            } else if (tree != null && age(tree, now).compareTo(maxStale) < 0) {
                source = Source.STALE_CACHE;
            } else {
                return count(new Eta(fallback.etaSeconds(Distance.metres(from, to)), Source.FALLBACK));
            }
        }
        long seconds = origin == dest ? fallback.etaSeconds(Distance.metres(from, to))
                : tree.seconds()[origin] + toCentre(from, origin) - toCentre(to, dest) / 2;
        return count(new Eta(Math.max(1, seconds), source));
    }

    /**
     * Seconds from a point to its cell's centre at the cell's speed, so two drivers in one
     * cell get different ETAs (the tree only knows centre-to-centre times). Half of it is
     * taken off at the pickup end: the tree's last edge already reaches the centre.
     */
    private long toCentre(GeoPoint p, int cell) {
        long metres = Distance.metres(p, graph.center(cell)) * fallback.detourPercent() / 100;
        long perHour = graph.speedKmh(cell) * 1_000L;
        return (metres * 3_600 + perHour - 1) / perHour;
    }

    private Tree route(int dest, Instant now) {
        if (now.isBefore(openUntil)) {
            return null; // breaker open: do not even try
        }
        routerCalls++;
        if (routerDown) {
            routerFailures++;
            if (++consecutiveFailures >= breakerThreshold) {
                openUntil = now.plus(breakerCooldown);
                consecutiveFailures = 0;
                breakerOpens++;
            }
            return null;
        }
        consecutiveFailures = 0;
        Tree tree = new Tree(graph.secondsTo(dest), now);
        cache.put(dest, tree);
        return tree;
    }

    private Eta count(Eta eta) {
        counts[eta.source().ordinal()]++;
        return eta;
    }

    private static Duration age(Tree t, Instant now) {
        return Duration.between(t.computedAt(), now);
    }

    /**
     * Failure injection: the routing service is down (every call fails).
     *
     * @param down true to fail every router call
     */
    public synchronized void routerDown(boolean down) {
        this.routerDown = down;
    }

    /**
     * @param source an ETA source
     * @return how many ETAs came from it
     */
    public synchronized long count(Source source) {
        return counts[source.ordinal()];
    }

    /** @return router calls made (a closed or half-open breaker) */
    public synchronized long routerCalls() {
        return routerCalls;
    }

    /** @return router calls that failed */
    public synchronized long routerFailures() {
        return routerFailures;
    }

    /** @return how often the breaker opened */
    public synchronized long breakerOpens() {
        return breakerOpens;
    }

    /** @return trees in the cache */
    public synchronized int cachedTrees() {
        return cache.size();
    }

    /** @return the graph */
    public RoadGraph graph() {
        return graph;
    }
}
