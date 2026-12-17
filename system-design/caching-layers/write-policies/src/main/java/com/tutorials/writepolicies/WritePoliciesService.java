package com.tutorials.writepolicies;

import com.tutorials.writepolicies.cache.CacheCluster;
import com.tutorials.writepolicies.consistency.ConsistencyChecker;
import com.tutorials.writepolicies.db.Database;
import com.tutorials.writepolicies.db.LatencyModel;
import com.tutorials.writepolicies.http.Json;
import com.tutorials.writepolicies.metrics.Metrics;
import com.tutorials.writepolicies.policy.CacheSystem;
import com.tutorials.writepolicies.policy.Operation;
import com.tutorials.writepolicies.policy.Policy;
import com.tutorials.writepolicies.policy.Runner;
import com.tutorials.writepolicies.policy.Settings;
import com.tutorials.writepolicies.support.TimeSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/**
 * The service behind the HTTP API: one independent deployment per policy (its own slow
 * in-memory database, its own three-node cache cluster on a consistent-hash ring), so a
 * client can compare policies side by side by changing {@code ?policy=}. Requests run their
 * {@link Operation} on the caller's thread with {@link Runner#sleeping}, so the response
 * time is what a real cache in front of a real database would show. A pump thread hands out
 * background work (write-back flushes, refresh-ahead reloads, invalidation retries) every
 * few milliseconds to a small worker pool.
 *
 * <p>A {@link ConsistencyChecker} per deployment counts stale reads (a read that started
 * after a write of the key was acknowledged and returned an older version); it is exported
 * as {@code cache_stale_reads_total}.
 *
 * @author Animesh Kumar Dubey
 */
public final class WritePoliciesService {

    /**
     * The knobs of the service.
     *
     * @param settings      cache policy settings shared by every deployment
     * @param latency       database latency model
     * @param nodes         cache nodes per deployment
     * @param capacity      entries per cache node
     * @param minSleepMicros smallest modelled cost the request thread actually sleeps
     */
    public record Config(Settings settings, LatencyModel latency, int nodes, int capacity, long minSleepMicros) {

        /** @return 3 nodes x 10,000 entries, standard latency (2 ms reads, 4 ms writes), default settings */
        public static Config defaults() {
            return new Config(new Settings(), LatencyModel.standard(), 3, 10_000, 1_000);
        }
    }

    /**
     * What a request got.
     *
     * @param policy  policy id
     * @param ok      success
     * @param value   value read (null for writes or items never written)
     * @param version version read or written
     * @param source  where it was served from or how it was stored
     * @param error   why it failed
     * @param refused refused by back-pressure
     * @param stale   a read older than an acknowledged write
     * @param micros  modelled latency
     * @param node    the cache node that owns the key now
     */
    public record Result(String policy, boolean ok, String value, long version, String source, String error,
                         boolean refused, boolean stale, long micros, String node) {
    }

    /** One policy's deployment. */
    private record Deployment(Policy policy, CacheSystem system, ConsistencyChecker checker) {
    }

    private final Map<Policy, Deployment> deployments = new LinkedHashMap<>();
    private final TimeSource time;
    private final Runner runner;
    private final Consumer<String> log;
    private final ScheduledExecutorService pump = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "write-policies-pump");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService workers = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "write-policies-background");
        t.setDaemon(true);
        return t;
    });

    /**
     * Wires one deployment per served policy and registers the gauges.
     *
     * @param config  knobs
     * @param time    clock in microseconds
     * @param metrics registry
     * @param log     one JSON line per background event worth seeing (node changes)
     */
    public WritePoliciesService(Config config, TimeSource time, Metrics metrics, Consumer<String> log) {
        this.time = time;
        this.log = log;
        this.runner = Runner.sleeping(time, config.minSleepMicros());
        long seed = 100;
        for (Policy p : Policy.served()) {
            Database db = new Database(config.latency(), seed++);
            CacheSystem sys = new CacheSystem(p, config.settings(), db,
                    CacheCluster.of(config.nodes(), config.capacity(), 100));
            deployments.put(p, new Deployment(p, sys, new ConsistencyChecker(false)));
        }
        gauge(metrics, "cache_dirty_entries", "Write-back records not yet in the database",
                d -> d.system().dirtyEntries());
        gauge(metrics, "cache_pending_invalidations", "Cache invalidations waiting for a retry",
                d -> d.system().pendingInvalidations());
        gauge(metrics, "db_write_calls_total", "Database write calls (a batch counts once)",
                d -> d.system().db().writeCalls());
        gauge(metrics, "db_rows_written_total", "Database rows changed", d -> d.system().db().rowsWritten());
        gauge(metrics, "db_reads_total", "Database reads", d -> d.system().db().reads());
        gauge(metrics, "cache_stale_reads_total", "Reads older than an acknowledged write",
                d -> d.checker().staleReads());
        gauge(metrics, "cache_flushed_rows_total", "Rows written by write-back flushes",
                d -> d.system().stats().flushedRows.get());
        gauge(metrics, "cache_back_pressure_rejects_total", "Writes refused because the dirty buffer was full",
                d -> d.system().stats().backPressureRejects.get());
    }

    private void gauge(Metrics metrics, String name, String help, ToLongFunction<Deployment> value) {
        metrics.gauge(name, help, () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (Deployment d : deployments.values()) {
                out.add(new Metrics.Sample(Map.of("policy", d.policy().id()), value.applyAsLong(d)));
            }
            return out;
        });
    }

    /**
     * Starts the background pump.
     *
     * @param everyMillis pump interval
     */
    public void start(long everyMillis) {
        pump.scheduleWithFixedDelay(this::pumpOnce, everyMillis, everyMillis, TimeUnit.MILLISECONDS);
    }

    /** Stops the pump and the workers. */
    public void stop() {
        pump.shutdownNow();
        workers.shutdownNow();
    }

    /** Hands out the due background work of every deployment once (what the pump does every tick). */
    public void pumpOnce() {
        long now = time.micros();
        for (Deployment d : deployments.values()) {
            for (Operation op : d.system().background(now)) {
                workers.submit(() -> runner.run(op));
            }
        }
    }

    /**
     * Reads an item.
     *
     * @param policyId policy id
     * @param key      item id
     * @return the result
     */
    public Result read(String policyId, String key) {
        Deployment d = deployment(policyId);
        long expected = d.checker().expectedAtLeast(key);
        Runner.Result r = runner.run(d.system().read(key));
        boolean stale = r.outcome().ok() && d.checker().read(key, expected, r.outcome().version());
        return result(d, key, r, stale);
    }

    /**
     * Writes an item.
     *
     * @param policyId policy id
     * @param key      item id
     * @param value    new value
     * @return the result
     */
    public Result write(String policyId, String key, String value) {
        Deployment d = deployment(policyId);
        Runner.Result r = runner.run(d.system().write(key, value));
        if (r.outcome().ok()) {
            d.checker().acked(key, r.outcome().version());
        }
        return result(d, key, r, false);
    }

    private static Result result(Deployment d, String key, Runner.Result r, boolean stale) {
        var o = r.outcome();
        String node = d.system().cluster().ring().nodes().isEmpty() ? null : d.system().cluster().owner(key).id();
        return new Result(d.policy().id(), o.ok(), o.value(), o.version(), o.source(), o.error(),
                o.backPressure(), stale, r.micros(), node);
    }

    /**
     * Counters of one deployment.
     *
     * @param policyId policy id
     * @return policy, ring, nodes, database and consistency counters
     */
    public Map<String, Object> stats(String policyId) {
        Deployment d = deployment(policyId);
        Map<String, Object> m = d.system().describe();
        m.put("reads", d.checker().reads());
        m.put("staleReads", d.checker().staleReads());
        m.put("ackedWrites", d.checker().ackedWrites());
        return m;
    }

    /** @return ids of the policies served */
    public List<String> policies() {
        List<String> out = new ArrayList<>();
        deployments.keySet().forEach(p -> out.add(p.id()));
        return out;
    }

    /**
     * Crashes a cache node of one deployment.
     *
     * @param policyId policy id
     * @param node     node id
     * @return what happened
     */
    public Map<String, Object> crash(String policyId, String node) {
        Deployment d = deployment(policyId);
        d.system().cluster().node(node);
        d.system().crashNode(node);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policy", d.policy().id());
        m.put("crashed", node);
        m.put("lostDirtyRecordsUnlessLoggedOrReplicated", d.system().cluster().node(node).dirtyCount());
        event("node_crashed", m);
        return m;
    }

    /**
     * Removes a crashed node from the ring (what a failure detector does).
     *
     * @param policyId policy id
     * @param node     node id
     * @return what happened
     */
    public Map<String, Object> detect(String policyId, String node) {
        Deployment d = deployment(policyId);
        d.system().cluster().node(node);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policy", d.policy().id());
        m.putAll(d.system().detectFailure(node, time.micros()));
        event("node_removed", m);
        return m;
    }

    /**
     * Restarts a node empty, replays its log and drains the handoff.
     *
     * @param policyId policy id
     * @param node     node id
     * @return what happened
     */
    public Map<String, Object> restart(String policyId, String node) {
        Deployment d = deployment(policyId);
        d.system().cluster().node(node);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policy", d.policy().id());
        m.putAll(d.system().restartNode(node, time.micros()));
        event("node_restarted", m);
        return m;
    }

    /**
     * Changes the database of one deployment.
     *
     * @param policyId    policy id
     * @param down        null to keep, else down or up
     * @param failureRate null to keep, else fraction of calls that fail
     * @return the database's counters
     */
    public Map<String, Object> database(String policyId, Boolean down, Double failureRate) {
        Deployment d = deployment(policyId);
        if (down != null) {
            d.system().db().setDown(down);
        }
        if (failureRate != null) {
            if (failureRate < 0 || failureRate > 1) {
                throw new IllegalArgumentException("failureRate must be between 0 and 1");
            }
            d.system().db().setFailureRate(failureRate);
        }
        return d.system().db().stats();
    }

    /**
     * Flushes every write-back buffer of one deployment now and waits (up to 5 s) for the
     * background flushes already in flight, so that afterwards the database holds every
     * write acknowledged before the call.
     *
     * @param policyId policy id
     * @return rows written by this call and dirty records left
     */
    public Map<String, Object> flush(String policyId) {
        Deployment d = deployment(policyId);
        int rows = d.system().flushAll();
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (d.system().dirtyEntries() > 0 && System.nanoTime() < deadline) {
            // A background flush took some records before flushAll ran; wait for its commit.
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            rows += d.system().flushAll();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policy", d.policy().id());
        m.put("rowsWritten", rows);
        m.put("dirtyEntries", d.system().dirtyEntries());
        return m;
    }

    /**
     * The database row of an item (for checks; bypasses the cache).
     *
     * @param policyId policy id
     * @param key      item id
     * @return version in the database, 0 if absent
     */
    public long databaseVersion(String policyId, String key) {
        return deployment(policyId).system().db().peek(key).version();
    }

    private Deployment deployment(String policyId) {
        Policy p = Policy.parse(policyId == null ? "cache-aside" : policyId);
        Deployment d = deployments.get(p);
        if (d == null) {
            throw new IllegalArgumentException("policy " + policyId + " is not served");
        }
        return d;
    }

    private void event(String msg, Map<String, Object> fields) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", Instant.now().toString());
        line.put("level", "WARN");
        line.put("msg", msg);
        line.putAll(fields);
        log.accept(Json.write(line));
    }
}
