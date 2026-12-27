package com.tutorials.changelog.sim;

import com.tutorials.changelog.cache.CacheCluster;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.cache.Delete;
import com.tutorials.changelog.consistency.Audit;
import com.tutorials.changelog.consistency.StalenessTracker;
import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.Database;
import com.tutorials.changelog.db.Snapshot;
import com.tutorials.changelog.invalidation.CheckpointStore;
import com.tutorials.changelog.invalidation.Invalidator;
import com.tutorials.changelog.invalidation.Packet;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.Latency;
import com.tutorials.changelog.support.Zipf;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * A discrete-event simulation that drives the real database, cache nodes and invalidator.
 *
 * <p>Every round trip is split into the moment it reaches the other side and the moment the
 * answer is back. Thousands of requests are under way at once, so slow fills meet deletes by
 * themselves, as often as the latency tail makes them. Same seed, same numbers, on every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class Simulation {

    /** Requests per second. */
    static final int RATE = 5_000;
    /** Seconds with requests. */
    static final int SECONDS = 20;
    /** Share of requests that write. */
    static final double WRITE_SHARE = 0.05;
    /** Share of reads that ask for a category list. */
    static final double CATEGORY_SHARE = 0.1;
    /** Share of writes whose app server dies right after the commit. Far too high, to see it in 20 s. */
    static final double CRASH_SHARE = 0.01;
    /** Items in the table. */
    static final int ITEMS = 10_000;
    /** Categories; item n is in category n modulo this. */
    static final int CATEGORIES = 200;
    /** Skew of the popularity of items. */
    static final double SKEW = 0.9;
    /** Cache nodes. */
    static final int NODES = 4;
    /** Entries per cache node. */
    static final int ENTRIES = 4_000;
    /** Age at which a commit can be read from the log. */
    static final long LOG_LAG = 2_000;
    /** Second of the run, counted from the first request, at which the invalidator stops. */
    static final int STOPS_AT = 8;
    /** Second at which it is back. */
    static final int BACK_AT = 10;

    private static final long SECOND = 1_000_000;
    private static final long ROUND = 1_000;
    /** By then the invalidator has settled the inserts that fill the table. */
    private static final long FIRST_REQUEST = SECOND;
    /** Seed of the golden file. */
    private static final long SEED = 42;

    private final Strategy strategy;
    private final boolean stops;
    private final EventLoop loop = new EventLoop();
    private final Latency latency = Latency.standard();
    private final Random random;
    private final Zipf popularity;
    private final Database db = new Database(4, loop::now);
    private final CacheCluster cluster;
    private final CheckpointStore store = new CheckpointStore();
    private final StalenessTracker tracker = new StalenessTracker(10_000);
    private final long[] staleBySecond = new long[SECONDS];
    private Invalidator invalidator;
    private long reads;
    private long hits;
    private long writes;
    private long appCrashes;
    private long packets;
    private long deletes;
    /** What the cache nodes had counted before the first request. */
    private CacheNode.Stats before;

    private Simulation(Strategy strategy, boolean stops, long seed) {
        this.strategy = strategy;
        this.stops = stops;
        this.random = new Random(seed);
        this.popularity = new Zipf(ITEMS, SKEW, new Random(seed + 1));
        CacheNode.Config node = new CacheNode.Config(ENTRIES, ENTRIES, 60 * SECOND, 10 * SECOND, strategy.versioned,
                true);
        this.cluster = new CacheCluster(NODES, node);
    }

    /**
     * Runs one strategy.
     *
     * @param strategy         who deletes
     * @param invalidatorStops true: the invalidator is down in seconds 8 and 9
     * @param seed             seed of all random choices
     * @return its numbers
     */
    public static SimResult run(Strategy strategy, boolean invalidatorStops, long seed) {
        return new Simulation(strategy, invalidatorStops, seed).run();
    }

    /** @return every strategy without a stop, then the ones with an invalidator with a stop */
    public static List<SimResult> runAll() {
        List<SimResult> out = new ArrayList<>();
        for (boolean stop : new boolean[] {false, true}) {
            for (Strategy s : Strategy.values()) {
                if (!stop || s.logDeletes) {
                    out.add(run(s, stop, SEED));
                }
            }
        }
        return out;
    }

    /**
     * @param results from {@link #runAll()}
     * @return settings and rows as they are in the golden file
     */
    public static Map<String, Object> toMap(List<SimResult> results) {
        Map<String, Object> setup = new LinkedHashMap<>();
        setup.put("requestsPerSecond", RATE);
        setup.put("seconds", SECONDS);
        setup.put("writePercent", WRITE_SHARE * 100);
        setup.put("appCrashPercentOfWrites", CRASH_SHARE * 100);
        setup.put("items", ITEMS);
        setup.put("categories", CATEGORIES);
        setup.put("zipf", SKEW);
        setup.put("cacheNodes", NODES);
        setup.put("entriesPerNode", ENTRIES);
        setup.put("logLagMs", LOG_LAG / 1_000);
        setup.put("invalidatorStopsAtSecond", STOPS_AT);
        setup.put("invalidatorIsBackAtSecond", BACK_AT);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("setup", setup);
        out.put("invalidatorRuns", results.stream().filter(r -> !r.invalidatorStops()).map(SimResult::toMap).toList());
        out.put("invalidatorStopsForTwoSeconds",
                results.stream().filter(SimResult::invalidatorStops).map(SimResult::toMap).toList());
        return out;
    }

    private SimResult run() {
        for (int i = 1; i <= ITEMS; i++) {
            db.put("p" + i, "c" + i % CATEGORIES, "v0");
        }
        if (strategy.logDeletes) {
            startInvalidator();
            loop.after(0, this::round);
            if (stops) {
                loop.after(FIRST_REQUEST + STOPS_AT * SECOND, () -> invalidator = null);
                loop.after(FIRST_REQUEST + BACK_AT * SECOND, this::startInvalidator);
            }
        }
        loop.after(FIRST_REQUEST, () -> {
            before = cluster.stats();
            request();
        });
        loop.run();
        CacheNode.Stats s = cluster.stats();
        List<Long> perSecond = Arrays.stream(staleBySecond).boxed().toList();
        return new SimResult(strategy, stops, reads, writes, appCrashes, percent(hits, reads), tracker.staleReads(),
                tracker.longestMicros() / 1_000.0, packets, deletes,
                percent(s.removed() - before.removed(), s.deletes() - before.deletes()), s.refusedFills(),
                db.reads() / SECONDS, Audit.staleKeys(db, cluster, loop.now()).size(), perSecond);
    }

    private static double percent(long part, long all) {
        return Math.round(1_000.0 * part / all) / 10.0;
    }

    private boolean arrivalsOver() {
        return loop.now() >= FIRST_REQUEST + SECONDS * SECOND;
    }

    // ---- requests ------------------------------------------------------------------------------

    private void request() {
        if (arrivalsOver()) {
            return;
        }
        int item = popularity.next();
        if (random.nextDouble() < WRITE_SHARE) {
            write(item);
        } else if (random.nextDouble() < CATEGORY_SHARE) {
            read(CacheKeys.category("c" + item % CATEGORIES));
        } else {
            read(CacheKeys.item("p" + item));
        }
        double gap = -Math.log(1 - random.nextDouble()) * SECOND / RATE;
        loop.after(Math.max(1, Math.round(gap)), this::request);
    }

    private void read(String key) {
        long began = loop.now();
        long half = latency.cacheMicros() / 2;
        CacheNode node = cluster.owner(key);
        loop.after(half, () -> {
            CacheNode.Entry entry = node.get(key, loop.now());
            if (entry != null) {
                hits++;
                loop.after(half, () -> answered(key, entry.version(), began));
                return;
            }
            long time = latency.sample(latency.readMicros(), random);
            loop.after(half + time / 2, () -> {
                Snapshot row = db.read(key);
                loop.after(time - time / 2, () -> {
                    answered(key, row.version(), began);
                    loop.after(half, () -> node.fill(key, row.value(), row.version(), loop.now()));
                });
            });
        });
    }

    private void answered(String key, long version, long began) {
        reads++;
        if (tracker.read(key, version, began) > 0) {
            staleBySecond[(int) ((began - FIRST_REQUEST) / SECOND)]++;
        }
    }

    private void write(int item) {
        long time = latency.sample(latency.writeMicros(), random);
        boolean dies = random.nextDouble() < CRASH_SHARE;
        loop.after(time / 2, () -> {
            Change change = db.put("p" + item, null, "v" + db.version());
            tracker.committed(change);
            writes++;
            appCrashes += dies ? 1 : 0;
            if (strategy.appDeletes && !dies) {
                loop.after(time - time / 2 + latency.cacheMicros() / 2, () -> CacheKeys.of(change).forEach(key -> {
                    packets++;
                    deletes++;
                    cluster.owner(key).delete(new Delete(key, change.version()), loop.now());
                }));
            }
        });
    }

    // ---- the invalidator -----------------------------------------------------------------------

    private void startInvalidator() {
        Invalidator.Config config = Invalidator.Config.standard()
                .batching(strategy.batchSize, strategy.flushDelayMicros).reading(100, LOG_LAG);
        invalidator = new Invalidator(db, cluster, store, config, CrashPlan.none());
    }

    private void round() {
        if (invalidator != null) {
            Invalidator current = invalidator;
            current.poll(loop.now());
            for (List<Packet> due = current.due(loop.now()); !due.isEmpty(); due = current.due(loop.now())) {
                due.forEach(packet -> deliver(current, packet));
            }
            current.save(loop.now());
        }
        // Slow requests can finish a little after the last arrival; run until all of that is settled.
        if (loop.now() < FIRST_REQUEST + (SECONDS + 1) * SECOND) {
            loop.after(ROUND, this::round);
        }
    }

    private void deliver(Invalidator sender, Packet packet) {
        // The 10,000 inserts before the first request are not part of the measurement.
        if (loop.now() >= FIRST_REQUEST) {
            packets++;
            deletes += packet.deletes().size();
        }
        long half = latency.cacheMicros() / 2;
        loop.after(half, () -> {
            packet.deletes().forEach(d -> cluster.node(packet.node()).delete(d, loop.now()));
            loop.after(half, () -> sender.acknowledge(packet, loop.now()));
        });
    }
}
