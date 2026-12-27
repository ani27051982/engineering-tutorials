// Author: Animesh Kumar Dubey
package com.tutorials.pool.examples;

import static com.tutorials.pool.examples.Common.MS;
import static com.tutorials.pool.examples.Common.SEC;
import static com.tutorials.pool.examples.Common.f;
import static com.tutorials.pool.examples.Common.map;

import com.tutorials.pool.app.Outcome;
import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.core.Stats;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.sim.Arrivals;
import com.tutorials.pool.sim.Recorder;
import com.tutorials.pool.wire.Query;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Worked example 3: the life of a pooled connection. A leak and the detector that names
 * where it came from; max lifetime with and without jitter across a fleet; idle timeout
 * after a burst; and a firewall that silently drops idle connections, against no
 * validation, validation on borrow and keepalive.
 *
 * @author Animesh Kumar Dubey
 */
public final class Lifecycle {

    /** Where the buggy code borrows (what a captured stack would show). */
    public static final String LEAKY_ORIGIN = "OrderExport.exportCsv(OrderExport.java:42) <- "
            + "ReportController.export(ReportController.java:17) <- ConnectionPool.acquire";

    private Lifecycle() {
    }

    /** @return the golden data */
    public static Map<String, Object> run() {
        List<String> summary = new ArrayList<>();
        Map<String, Object> leakBug = leak(false);
        Map<String, Object> leakFixed = leak(true);
        summary.add("Leak: pool 10, 500 requests/s for 10 s; 1% go through an export path that forgets to return "
                + "the connection on its error branch; leak threshold 2 s:");
        summary.add(f("  buggy: %s leaked, pool exhausted at %s s, then %s of %s requests timed out waiting; "
                + "%s leak warnings", leakBug.get("leaked"), leakBug.get("exhaustedAtSec"),
                leakBug.get("acquireTimeouts"), leakBug.get("requests"), leakBug.get("leakWarnings")));
        summary.add("  first warning: " + leakBug.get("firstWarning"));
        summary.add(f("  fixed (return in finally): %s leaked, %s timed out, %s warnings (the %s exports still "
                + "fail on the bad row, as they should)", leakFixed.get("leaked"), leakFixed.get("acquireTimeouts"),
                leakFixed.get("leakWarnings"), leakFixed.get("exportErrors")));

        summary.add("Max lifetime 20 s, 50 instances * pool 20 = 1,000 sessions opened at deploy, 2,000 requests/s"
                + " for 80 s; most sessions opened per 100 ms around each expiry (cycle 1 to 4):");
        summary.add(f("%-7s %11s %22s %14s %13s %11s %12s", "jitter", "reconnects", "opens/100 ms by cycle",
                "startup queue", "smallest pool", "p99 quiet", "p99 expiry"));
        List<Object> lifetime = new ArrayList<>();
        for (double j : new double[] {0.0, 0.025, 0.10}) {
            Map<String, Object> r = lifetime(j);
            lifetime.add(r);
            StringBuilder per = new StringBuilder();
            int queue = 0;
            for (Object o : (List<?>) r.get("cycles")) {
                Map<?, ?> c = (Map<?, ?>) o;
                per.append(per.length() == 0 ? "" : ", ").append(c.get("maxOpensPer100ms"));
                queue = Math.max(queue, ((Number) c.get("peakStartupQueue")).intValue());
            }
            summary.add(f("%-7s %11d %22s %14d %13d %11.2f %12.2f", f("%.1f%%", j * 100), r.get("reconnects"), per,
                    queue, r.get("smallestPool"), r.get("p99QuietMs"), r.get("p99AroundExpiryMs")));
        }

        Map<String, Object> idle = idleTimeout();
        summary.add(f("Idle timeout 5 s (min idle 5, max 30): a burst of 6,000/s for 1 s grew the pool to %s; "
                + "%s connections closed for idle timeout; %s left at the end.", idle.get("peakSize"),
                idle.get("closedIdle"), idle.get("endSize")));

        summary.add("Firewall drops connections idle over 350 s; pool 5; 20 requests every 10 minutes for 1 hour:");
        summary.add(f("%-12s %6s %8s %13s %8s %10s %12s", "validation", "ok", "errors", "query timeouts", "p99 ms",
                "pings", "silent drops"));
        List<Object> validation = new ArrayList<>();
        for (PoolConfig.Validation v : PoolConfig.Validation.values()) {
            Map<String, Object> r = validation(v);
            validation.add(r);
            summary.add(f("%-12s %6d %8d %13d %8.2f %10d %12d", v, r.get("ok"), r.get("errors"), r.get("queryTimeouts"),
                    r.get("p99Ms"), r.get("pings"), r.get("silentDrops")));
        }
        return map("scenario", "lifecycle", "leak", map("buggy", leakBug, "fixed", leakFixed),
                "maxLifetime", lifetime, "idleTimeout", idle, "validation", validation, "summary", summary);
    }

    static Map<String, Object> leak(boolean fixed) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(51);
        DatabaseServer db = Common.db(s, c -> { });
        PoolConfig pc = PoolConfig.fixed("app", 10);
        pc.leakThresholdMicros = 2 * SEC;
        List<String> warnings = new ArrayList<>();
        ConnectionPool pool = new ConnectionPool(db, pc, line -> {
            if (line.contains("leak suspected")) {
                warnings.add(line);
            }
        }).start();
        Recorder rec = new Recorder(0, 0);
        long[] leaked = new long[1];
        Arrivals.poisson(s, rnd, SEC, 11 * SEC, t -> 500, seq -> {
            long start = s.now();
            boolean export = seq % 100 == 37;
            String origin = export ? LEAKY_ORIGIN : "CheckoutService.placeOrder(CheckoutService.java:88) <- "
                    + "ConnectionPool.acquire";
            pool.acquire("req-" + seq, origin, lease -> db.execute(lease.conn(), Common.checkout(rnd), r -> {
                boolean errorBranch = export; // the export hits a bad row and throws
                if (!errorBranch || fixed) {
                    lease.close();
                } else {
                    leaked[0]++;
                }
                rec.record(start, new Outcome(errorBranch ? Outcome.Status.QUERY_ERROR : Outcome.Status.OK,
                        s.now() - start, lease.waitedMicros(), 1, r, null));
            }), failure -> rec.record(start, new Outcome(Outcome.Status.ACQUIRE_TIMEOUT, s.now() - start,
                    s.now() - start, 1, null, null)));
        });
        long exhausted = -1;
        for (long t = SEC; t <= 12 * SEC; t += 10 * MS) {
            s.runUntil(t);
            if (exhausted < 0 && pool.active() == 10 && leaked[0] >= 10) {
                exhausted = t;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requests", rec.total());
        m.put("errors", rec.errors());
        m.put("acquireTimeouts", rec.count(Outcome.Status.ACQUIRE_TIMEOUT));
        m.put("exportErrors", rec.count(Outcome.Status.QUERY_ERROR));
        m.put("leaked", leaked[0]);
        m.put("exhaustedAtSec", exhausted < 0 ? null : Stats.round((exhausted - SEC) / 1e6, 2));
        m.put("leakWarnings", warnings.size());
        m.put("firstWarning", warnings.isEmpty() ? null : warnings.get(0));
        return m;
    }

    static Map<String, Object> lifetime(double jitter) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(61);
        DatabaseServer db = Common.db(s, c -> c.maxConnections = 1_200);
        List<QueryRunner> fleet = new ArrayList<>();
        List<ConnectionPool> pools = new ArrayList<>();
        long life = 20 * SEC;
        for (int i = 0; i < 50; i++) {
            PoolConfig pc = PoolConfig.fixed("app-" + i, 20);
            pc.maxLifetimeMicros = life;
            pc.jitter = jitter;
            pc.seed = 100 + i;
            pc.maxConcurrentCreates = 20;
            ConnectionPool p = new ConnectionPool(db, pc, l -> { }).start();
            pools.add(p);
            fleet.add(new QueryRunner(db, p, new QueryRunner.Options()));
        }
        Recorder all = new Recorder(0, 0);
        Stats.Samples quiet = new Stats.Samples();
        Stats.Samples expiry = new Stats.Samples();
        Arrivals.poisson(s, rnd, 2 * SEC, 82 * SEC, t -> 2_000, seq -> {
            long start = s.now();
            fleet.get((int) (seq % fleet.size())).run("req-" + seq, "checkout", Common.checkout(rnd), o -> {
                all.record(start, o);
                if (o.ok()) {
                    (nearExpiry(start, life, jitter) ? expiry : quiet).add(o.totalMicros());
                }
            });
        });
        s.runUntil(2 * SEC);
        List<Object> cycles = new ArrayList<>();
        int smallest = Integer.MAX_VALUE;
        for (int cycle = 1; cycle <= 4; cycle++) {
            // Every reopened connection draws its lifetime again, so the expiries spread further each cycle.
            long from = firstExpiry(cycle, life, jitter) - 3 * SEC;
            s.runUntil(from);
            db.resetPeaks();
            long last = db.accepted();
            long maxPer100 = 0;
            for (long t = from; t <= cycle * life + 3 * SEC; t += 10 * MS) {
                s.runUntil(t);
                if (t % (100 * MS) == 0) {
                    maxPer100 = Math.max(maxPer100, db.accepted() - last);
                    last = db.accepted();
                }
                for (ConnectionPool p : pools) {
                    smallest = Math.min(smallest, p.idle() + p.active());
                }
            }
            cycles.add(map("cycle", cycle, "maxOpensPer100ms", maxPer100, "peakStartupQueue",
                    db.peakStartupQueue()));
        }
        s.runUntil(84 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jitterPct", Stats.round(jitter * 100, 1));
        m.put("reconnects", db.accepted() - 1_000);
        m.put("cycles", cycles);
        m.put("smallestPool", smallest);
        m.put("p99QuietMs", quiet.ms(0.99));
        m.put("p99AroundExpiryMs", expiry.ms(0.99));
        m.putAll(all.summary(80));
        return m;
    }

    /** @return the earliest a session can reach the end of its n-th lifetime when each may be shorter by the jitter */
    private static long firstExpiry(int cycle, long life, double jitter) {
        return Math.round(cycle * life * (1 - jitter));
    }

    private static boolean nearExpiry(long t, long life, double jitter) {
        for (int cycle = 1; cycle <= 4; cycle++) {
            if (t >= firstExpiry(cycle, life, jitter) - 2 * SEC && t < cycle * life + 2 * SEC) {
                return true;
            }
        }
        return false;
    }

    static Map<String, Object> idleTimeout() {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(71);
        DatabaseServer db = Common.db(s, c -> { });
        PoolConfig pc = PoolConfig.fixed("app", 30);
        pc.minIdle = 5;
        pc.idleTimeoutMicros = 5 * SEC;
        pc.maxConcurrentCreates = 8;
        ConnectionPool pool = new ConnectionPool(db, pc, l -> { }).start();
        QueryRunner runner = new QueryRunner(db, pool, new QueryRunner.Options());
        Common.openLoad(s, rnd, runner, SEC, 12 * SEC, Arrivals.burst(300, 6_000, SEC, 2 * SEC),
                () -> Common.checkout(rnd), "checkout", 0, 0);
        List<Object> sizes = new ArrayList<>();
        int peak = 0;
        for (long t = 0; t <= 12 * SEC; t += 500 * MS) {
            s.runUntil(t);
            sizes.add(List.of(Stats.round(t / 1e6, 1), pool.total(), Common.mb(db.memoryBytes())));
            peak = Math.max(peak, pool.total());
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("peakSize", peak);
        m.put("closedIdle", pool.closedBy().getOrDefault("idle timeout", 0L));
        m.put("endSize", pool.total());
        m.put("timeline", sizes);
        return m;
    }

    static Map<String, Object> validation(PoolConfig.Validation v) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(81);
        DatabaseServer db = Common.db(s, c -> c.firewallIdleMicros = 350 * SEC);
        PoolConfig pc = PoolConfig.fixed("app", 5);
        pc.validation = v;
        pc.keepaliveMicros = 120 * SEC;
        pc.acquireTimeoutMicros = 3 * SEC;
        pc.housekeepingMicros = 30 * SEC;
        ConnectionPool pool = new ConnectionPool(db, pc, l -> { }).start();
        QueryRunner runner = new QueryRunner(db, pool, new QueryRunner.Options());
        Recorder rec = new Recorder(0, 0);
        for (int burst = 0; burst < 6; burst++) {
            long at = SEC + burst * 600 * SEC;
            for (int i = 0; i < 20; i++) {
                long t = at + i * 50 * MS;
                int id = burst * 20 + i;
                s.at(t, () -> {
                    long start = s.now();
                    runner.run("req-" + id, "nightlyJob", Query.read("u" + id), o -> rec.record(start, o));
                });
            }
        }
        s.runUntil(3_700 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("validation", v.name());
        m.put("requests", rec.total());
        m.put("ok", rec.good());
        m.put("errors", rec.errors());
        m.put("queryTimeouts", rec.count(Outcome.Status.QUERY_TIMEOUT));
        m.put("p99Ms", rec.latency().ms(0.99));
        m.put("pings", pool.validations());
        m.put("pingFailures", pool.validationFailures());
        m.put("silentDrops", db.silentDrops());
        return m;
    }
}
