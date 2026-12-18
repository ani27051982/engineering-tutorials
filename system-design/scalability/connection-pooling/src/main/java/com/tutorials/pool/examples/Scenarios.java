// Author: Animesh Kumar Dubey
package com.tutorials.pool.examples;

import com.tutorials.pool.sim.LoadSimulation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The worked examples. Each one builds databases, pools and load on a virtual clock with
 * fixed seeds, runs it and returns what happened as plain maps and lists. {@link #main}
 * ({@code make run-all}) prints each example's summary lines; the same data is stored in
 * {@code tests/regression/golden/<name>.json} ({@code make golden}) and compared by the
 * regression tests on every run.
 *
 * <ol>
 *   <li>{@code pool_vs_no_pool}: connect per request against a pool; HTTP keep-alive.</li>
 *   <li>{@code sizing_and_waiting}: formula, Little's law and the measured sweep; acquire
 *       timeout; FIFO against LIFO under overload.</li>
 *   <li>{@code lifecycle}: leak detection, max lifetime with and without jitter, idle
 *       timeout, validation on borrow against keepalive.</li>
 *   <li>{@code fleet_and_pooler}: 50 instances against max_connections 500, the external
 *       pooler, what transaction pooling breaks, and a bulkhead.</li>
 *   <li>{@code failover}: stale connections, retry and flush; the reconnect storm.</li>
 *   <li>{@code shards_and_replicas}: pools per shard and replica, read-your-writes, skew
 *       and rebalancing.</li>
 *   <li>{@code load_test}: the load simulation table.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class Scenarios {

    private Scenarios() {
    }

    /** @return scenario name to a function that runs it */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> s = new LinkedHashMap<>();
        s.put("pool_vs_no_pool", PoolVsNoPool::run);
        s.put("sizing_and_waiting", SizingAndWaiting::run);
        s.put("lifecycle", Lifecycle::run);
        s.put("fleet_and_pooler", FleetAndPooler::run);
        s.put("failover", Failover::run);
        s.put("shards_and_replicas", ShardsAndReplicas::run);
        s.put("load_test", Scenarios::loadTest);
        return s;
    }

    /**
     * Prints every scenario's summary (or only the ones named).
     *
     * @param args optional scenario names
     */
    public static void main(String[] args) {
        for (Map.Entry<String, Supplier<Object>> e : all().entrySet()) {
            if (args.length > 0 && !List.of(args).contains(e.getKey())) {
                continue;
            }
            System.out.println("=== " + e.getKey() + " ===");
            Object data = e.getValue().get();
            for (Object line : (List<?>) ((Map<?, ?>) data).get("summary")) {
                System.out.println(line);
            }
            System.out.println();
        }
    }

    /** @return the load simulation as golden data */
    public static Map<String, Object> loadTest() {
        LoadSimulation.Workload w = LoadSimulation.Workload.standard();
        List<Object> rows = new ArrayList<>();
        List<String> summary = new ArrayList<>(header(w));
        for (LoadSimulation.Result r : LoadSimulation.runAll()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("config", r.config());
            m.put("requests", r.requests());
            m.put("ok", r.ok());
            m.put("errors", r.errors());
            m.put("errorRatePct", com.tutorials.pool.core.Stats.round(100.0 * r.errors() / r.requests(), 2));
            m.put("goodputPerSec", r.goodputPerSec());
            m.put("p50Ms", r.p50Ms());
            m.put("p95Ms", r.p95Ms());
            m.put("p99Ms", r.p99Ms());
            m.put("waitP99Ms", r.waitP99Ms());
            m.put("acquireTimeouts", r.timeouts());
            m.put("broken", r.broken());
            m.put("created", r.created());
            m.put("peakDbSessions", r.peakDbSessions());
            m.put("peakDbActive", r.peakDbActive());
            m.put("refusedConnects", r.refused());
            m.put("failures", r.failures());
            rows.add(m);
            summary.add(row(r));
        }
        Map<String, Object> wl = Common.map("instances", w.instances(), "ratePerSec", w.ratePerSec(), "burstPerSec",
                w.burstPerSec(), "burstFromMs", w.burstFromMs(), "burstToMs", w.burstToMs(), "failoverAtMs",
                w.failoverAtMs(), "failoverDownMs", w.failoverDownMs(), "durationMs", w.durationMs(), "deadlineMs",
                w.deadlineMs(), "maxConnections", w.maxConnections(), "seed", w.seed());
        return Common.map("scenario", "load_test", "workload", wl, "rows", rows, "summary", summary);
    }

    /**
     * @param w the workload
     * @return the table header lines
     */
    public static List<String> header(LoadSimulation.Workload w) {
        return List.of(
                Common.f("%d instances, %,.0f checkout queries/s (1 ms CPU + 1 ms I/O, exponential) for %d s, burst to "
                        + "%,.0f/s from %.0f s to %.0f s, failover at %.0f s (down %d ms);", w.instances(),
                        w.ratePerSec(), w.durationMs() / 1000, w.burstPerSec(), w.burstFromMs() / 1000.0,
                        w.burstToMs() / 1000.0, w.failoverAtMs() / 1000.0, w.failoverDownMs()),
                Common.f("database 8 cores, max_connections %d; clients give up after %d ms; latency includes the "
                        + "acquire wait", w.maxConnections(), w.deadlineMs()),
                Common.f("%-36s %8s %7s %9s %8s %8s %8s %9s %8s %8s %8s", "configuration", "requests", "error%",
                        "goodput/s", "p50 ms", "p95 ms", "p99 ms", "timeouts", "created", "db peak", "refused"));
    }

    /**
     * @param r a result
     * @return its table line
     */
    public static String row(LoadSimulation.Result r) {
        return Common.f("%-36s %8d %6.2f%% %9.1f %8.2f %8.2f %8.2f %9d %8d %8d %8d", r.config(), r.requests(),
                100.0 * r.errors() / r.requests(), r.goodputPerSec(), r.p50Ms(), r.p95Ms(), r.p99Ms(), r.timeouts(),
                r.created(), r.peakDbSessions(), r.refused());
    }
}
