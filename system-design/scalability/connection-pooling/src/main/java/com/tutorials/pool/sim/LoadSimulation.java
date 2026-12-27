// Author: Animesh Kumar Dubey
package com.tutorials.pool.sim;

import com.tutorials.pool.app.Outcome;
import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.core.Backoff;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.core.Stats;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.db.DbConfig;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.wire.Query;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * The deterministic load test ({@code make load-test}, part a). A fleet of application
 * instances sends checkout queries (exponential, 1 ms CPU and 1 ms I/O on average) to one
 * database on a virtual clock: steady load, a burst to 2.6 times the rate, then a failover.
 * Each configuration runs the same arrivals with the same seed; only the pooling differs.
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadSimulation {

    private static final long SEC = 1_000_000;
    private static final long MS = 1_000;

    /**
     * The workload, shared by every configuration.
     *
     * @param instances      application instances
     * @param ratePerSec     steady arrivals per second (Poisson)
     * @param burstPerSec    arrivals per second during the burst
     * @param burstFromMs    burst start (ms after load starts)
     * @param burstToMs      burst end
     * @param failoverAtMs   when the primary fails over (ms after load starts)
     * @param failoverDownMs how long the database refuses connections
     * @param durationMs     how long load runs
     * @param deadlineMs     clients give up after this
     * @param maxConnections database max_connections
     * @param seed           random seed
     */
    public record Workload(int instances, double ratePerSec, double burstPerSec, long burstFromMs, long burstToMs,
                           long failoverAtMs, long failoverDownMs, long durationMs, long deadlineMs,
                           int maxConnections, long seed) {

        /** @return the standard workload behind the README table */
        public static Workload standard() {
            return new Workload(10, 3_500, 9_000, 3_000, 4_000, 6_000, 300, 8_000, 1_000, 300, 2026);
        }
    }

    /**
     * One configuration.
     *
     * @param name          label
     * @param poolSize      connections per instance (0 = connect per request)
     * @param acquireMs     acquire timeout in ms (Long.MAX_VALUE = wait forever)
     * @param failoverAware retry once and flush the pool on a broken connection
     */
    public record Config(String name, int poolSize, long acquireMs, boolean failoverAware) {
    }

    /**
     * What one configuration did.
     *
     * @param config         label
     * @param requests       requests sent
     * @param ok             answered in time
     * @param errors         failed or answered after the client gave up
     * @param goodputPerSec  ok per second of load
     * @param p50Ms          latency median (acquire wait included), successful requests
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param waitP99Ms      acquire wait, 99th percentile
     * @param timeouts       acquire timeouts
     * @param broken         requests that failed on a stale connection
     * @param created        connections opened (pools) or sessions opened (no pool)
     * @param peakDbSessions most sessions open on the database at once
     * @param peakDbActive   most statements running at once
     * @param refused        connection attempts refused (too many clients, or the database down)
     * @param failures       errors by kind
     */
    public record Result(String config, long requests, long ok, long errors, double goodputPerSec, double p50Ms,
                         double p95Ms, double p99Ms, double waitP99Ms, long timeouts, long broken, long created,
                         int peakDbSessions, int peakDbActive, long refused, Map<String, Long> failures) {
    }

    private LoadSimulation() {
    }

    /** @return the configurations, in table order */
    public static List<Config> configs() {
        return List.of(
                new Config("no pool (connect per request)", 0, 0, true),
                new Config("pool 2 x 10 (20 total)", 2, 500, true),
                new Config("pool 4 x 10 (40 total)", 4, 500, true),
                new Config("pool 25 x 10 (250 total)", 25, 500, true),
                new Config("pool 2 x 10, acquire timeout 900 ms", 2, 900, true));
    }

    /** @return every configuration run on the standard workload */
    public static List<Result> runAll() {
        List<Result> out = new ArrayList<>();
        for (Config c : configs()) {
            out.add(run(Workload.standard(), c));
        }
        return out;
    }

    /**
     * @param w the workload
     * @param c the configuration
     * @return what happened
     */
    public static Result run(Workload w, Config c) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(w.seed());
        DbConfig dc = new DbConfig();
        dc.maxConnections = w.maxConnections();
        DatabaseServer db = new DatabaseServer(s, dc);
        List<QueryRunner> fleet = new ArrayList<>();
        List<ConnectionPool> pools = new ArrayList<>();
        QueryRunner.Options opt = c.failoverAware() ? new QueryRunner.Options() : QueryRunner.Options.naive();
        for (int i = 0; i < w.instances(); i++) {
            ConnectionPool p = null;
            if (c.poolSize() > 0) {
                PoolConfig pc = PoolConfig.fixed("app-" + i, c.poolSize());
                pc.acquireTimeoutMicros = c.acquireMs() == Long.MAX_VALUE ? Long.MAX_VALUE : c.acquireMs() * MS;
                pc.reconnect = c.failoverAware() ? Backoff.standard() : Backoff.naive();
                pc.seed = w.seed() + i;
                p = new ConnectionPool(db, pc, l -> { }).start();
                pools.add(p);
            }
            fleet.add(new QueryRunner(db, p, opt));
        }
        long start = SEC; // pools fill during the first second
        Recorder rec = new Recorder(w.deadlineMs() * MS, 0);
        long[] sent = new long[1];
        Arrivals.poisson(s, rnd, start, start + w.durationMs() * MS,
                Arrivals.burst(w.ratePerSec(), w.burstPerSec(), start + w.burstFromMs() * MS,
                        start + w.burstToMs() * MS), seq -> {
                            long t0 = s.now();
                            sent[0]++;
                            Query q = Query.work(exp(rnd, Query.CPU), exp(rnd, Query.IO));
                            fleet.get((int) (seq % fleet.size())).run("req-" + seq, "checkout", q,
                                    o -> rec.record(t0, o));
                        });
        s.schedule(start + w.failoverAtMs() * MS, () -> db.failover(w.failoverDownMs() * MS));
        s.runUntil(start);
        db.resetPeaks();
        s.runUntil(start + w.durationMs() * MS + 5 * SEC);
        long timeouts = 0;
        long created = 0;
        for (ConnectionPool p : pools) {
            timeouts += p.timeouts();
            created += p.created();
        }
        if (pools.isEmpty()) {
            created = db.accepted();
        }
        Stats.Samples lat = rec.latency();
        Map<String, Long> failures = new LinkedHashMap<>();
        for (Outcome.Status st : Outcome.Status.values()) {
            if (st != Outcome.Status.OK && rec.count(st) > 0) {
                failures.put(st.name(), rec.count(st));
            }
        }
        if (rec.late() > 0) {
            failures.put("LATE", rec.late());
        }
        long unfinished = sent[0] - rec.total();
        if (unfinished > 0) {
            failures.put("UNFINISHED", unfinished);
        }
        return new Result(c.name(), sent[0], rec.good(), sent[0] - rec.good(),
                Stats.round(rec.good() / (w.durationMs() / 1000.0), 1), lat.ms(0.50), lat.ms(0.95), lat.ms(0.99),
                rec.waits().ms(0.99), timeouts, rec.count(Outcome.Status.BROKEN), created, db.peakConnections(),
                db.peakActive(), db.refusedTooMany() + db.refusedDown(), failures);
    }

    private static long exp(SplittableRandom r, long mean) {
        return Math.max(1, Math.round(-Math.log(1 - r.nextDouble()) * mean));
    }
}
