// Author: Animesh Kumar Dubey
package com.tutorials.pool.examples;

import static com.tutorials.pool.examples.Common.MS;
import static com.tutorials.pool.examples.Common.SEC;
import static com.tutorials.pool.examples.Common.f;
import static com.tutorials.pool.examples.Common.map;

import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.core.Stats;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.db.DbConfig;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.sim.Arrivals;
import com.tutorials.pool.sim.Recorder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Worked example 2: how big the pool should be, and what a borrower does when it is full.
 *
 * <ul>
 *   <li>The formula (cores * 2 + spindles) and Little's law give a starting point.</li>
 *   <li>A closed-loop sweep (400 busy clients) measures throughput per pool size: it peaks
 *       near the formula and falls as more connections fight over the same cores.</li>
 *   <li>An open-loop sweep (4,000 requests/s with a 1 s burst to 8,000) shows what a too
 *       large pool does in production: the burst pushes concurrency up, the database slows
 *       down, and it never catches up.</li>
 *   <li>Under overload: fail fast versus a bounded wait versus an unbounded wait, and FIFO
 *       versus LIFO hand-off.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class SizingAndWaiting {

    private SizingAndWaiting() {
    }

    /** @return the golden data */
    public static Map<String, Object> run() {
        List<String> summary = new ArrayList<>();
        DbConfig d = new DbConfig();
        int formula = PoolConfig.formulaSize(d.cores, d.spindles);
        long hold = Common.ms(lowLoadHold()) > 0 ? lowLoadHold() : 0;
        double busy = PoolConfig.littlesLaw(4_000, hold);
        summary.add(f("Formula: %d cores * 2 + %d spindle = %d connections for the whole database.", d.cores,
                d.spindles, formula));
        summary.add(f("Little's law: 4,000 requests/s * %.2f ms held per request (measured at low load) = %.1f "
                + "busy connections on average.", hold / 1000.0, busy));

        summary.add("Closed loop: 400 clients, no think time, 2 s per size (throughput the database can give):");
        summary.add(f("%6s %12s %8s %8s %8s", "size", "queries/s", "p50 ms", "p99 ms", "db active"));
        List<Object> closed = new ArrayList<>();
        int best = 0;
        double bestX = 0;
        for (int n : new int[] {4, 8, 12, 16, 17, 20, 24, 32, 48, 64, 128, 256}) {
            Map<String, Object> r = closedLoop(n);
            closed.add(r);
            double x = (double) r.get("throughputPerSec");
            if (x > bestX) {
                bestX = x;
                best = n;
            }
            summary.add(f("%6d %12.0f %8.2f %8.2f %8d", n, x, r.get("p50Ms"), r.get("p99Ms"), r.get("peakDbActive")));
        }
        summary.add(f("Peak at %d connections (%.0f queries/s); the formula's %d is within %.1f%% of it.", best, bestX,
                formula, 100 * (1 - (double) ((Map<?, ?>) closed.get(4)).get("throughputPerSec") / bestX)));

        summary.add("Open loop: 4,000 requests/s for 8 s with a burst to 8,000/s from 2 s to 3 s, acquire timeout 1 s:");
        summary.add(f("%6s %9s %7s %8s %8s %8s %10s %9s", "size", "goodput/s", "errors", "p50 ms", "p95 ms", "p99 ms",
                "wait p99", "db active"));
        List<Object> open = new ArrayList<>();
        for (int n : new int[] {8, 12, 17, 24, 32, 48, 64, 128}) {
            Map<String, Object> r = openSweep(n);
            open.add(r);
            summary.add(f("%6d %9.1f %7d %8.2f %8.2f %8.2f %10.2f %9d", n, r.get("goodputPerSec"), r.get("errors"),
                    r.get("p50Ms"), r.get("p95Ms"), r.get("p99Ms"), r.get("waitP99Ms"), r.get("peakDbActive")));
        }

        summary.add("Overload: pool 17, 9,000 requests/s for 3 s then 2,000/s for 3 s; clients give up after 1 s:");
        summary.add(f("%-22s %6s %6s %9s %7s %8s %8s %8s", "acquire timeout", "good", "late", "timeouts", "queue",
                "p50 ms", "p99 ms", "drained"));
        List<Object> waiting = new ArrayList<>();
        Object[][] modes = {{"fail fast (0)", 0L}, {"bounded (100 ms)", 100 * MS}, {"unbounded", Long.MAX_VALUE}};
        for (Object[] mode : modes) {
            Map<String, Object> r = overload((String) mode[0], (Long) mode[1], PoolConfig.Fairness.FIFO, 9_000, SEC);
            waiting.add(r);
            summary.add(f("%-22s %6d %6d %9d %7d %8.2f %8.2f %8s", mode[0], r.get("ok"), r.get("late"),
                    r.get("rejectedOrTimedOut"), r.get("peakQueue"), r.get("p50Ms"), r.get("p99Ms"),
                    r.get("drainedAtMs") + " ms"));
        }

        summary.add("Fairness: pool 17, acquire timeout 1 s, clients give up after 500 ms; 3 s at 5,500/s (busy) or 9,000/s (overload), then 2,000/s:");
        summary.add(f("%-8s %7s %7s %7s %9s %8s %8s", "order", "rate", "good", "late", "timeouts", "p50 ms", "p99 ms"));
        List<Object> fairness = new ArrayList<>();
        for (int rate : new int[] {5_500, 9_000}) {
            for (PoolConfig.Fairness fair : PoolConfig.Fairness.values()) {
                Map<String, Object> r = overload(fair.name(), SEC, fair, rate, 500 * MS);
                fairness.add(r);
                summary.add(f("%-8s %7d %7d %7d %9d %8.2f %8.2f", fair, rate, r.get("ok"), r.get("late"),
                        r.get("rejectedOrTimedOut"), r.get("p50Ms"), r.get("p99Ms")));
            }
        }
        return map("scenario", "sizing_and_waiting", "formula", formula, "holdMs", Common.ms(hold),
                "littlesLawBusy", Stats.round(busy, 2), "closedLoop", closed, "bestSize", best,
                "openLoop", open, "acquireTimeout", waiting, "fairness", fairness, "summary", summary);
    }

    /** Mean time a request holds a connection at low load (100 requests/s). */
    static long lowLoadHold() {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(21);
        DatabaseServer db = Common.db(s, c -> c.maxConnections = 1_000);
        ConnectionPool pool = new ConnectionPool(db, PoolConfig.fixed("app", 17), l -> { }).start();
        QueryRunner runner = new QueryRunner(db, pool, new QueryRunner.Options());
        Common.openLoad(s, rnd, runner, SEC, 11 * SEC, t -> 100, () -> Common.checkout(rnd), "checkout", 0, 0);
        s.runUntil(12 * SEC);
        return pool.usage().sumMicros() / pool.usage().count();
    }

    static Map<String, Object> closedLoop(int n) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(7);
        DatabaseServer db = Common.db(s, c -> c.maxConnections = 1_000);
        PoolConfig pc = PoolConfig.fixed("app", n);
        pc.acquireTimeoutMicros = Long.MAX_VALUE;
        pc.maxConcurrentCreates = n;
        ConnectionPool pool = new ConnectionPool(db, pc, l -> { }).start();
        s.runUntil(SEC);
        QueryRunner runner = new QueryRunner(db, pool, new QueryRunner.Options());
        Stats.Samples lat = new Stats.Samples();
        long end = 3 * SEC;
        for (int c = 0; c < 400; c++) {
            Runnable[] loop = new Runnable[1];
            loop[0] = () -> runner.run("c", "loop", Common.checkout(rnd), o -> {
                if (s.now() < end) {
                    lat.add(o.totalMicros());
                    loop[0].run();
                }
            });
            s.schedule(0, loop[0]);
        }
        s.runUntil(end);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("size", n);
        m.put("throughputPerSec", Stats.round(lat.count() / 2.0, 1));
        m.put("p50Ms", lat.ms(0.50));
        m.put("p99Ms", lat.ms(0.99));
        m.put("peakDbActive", db.peakActive());
        return m;
    }

    static Map<String, Object> openSweep(int n) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(31);
        DatabaseServer db = Common.db(s, c -> c.maxConnections = 1_000);
        PoolConfig pc = PoolConfig.fixed("app", n);
        pc.acquireTimeoutMicros = SEC;
        pc.maxConcurrentCreates = n;
        ConnectionPool pool = new ConnectionPool(db, pc, l -> { }).start();
        QueryRunner runner = new QueryRunner(db, pool, new QueryRunner.Options());
        Recorder rec = Common.openLoad(s, rnd, runner, SEC, 9 * SEC,
                Arrivals.burst(4_000, 8_000, 3 * SEC, 4 * SEC), () -> Common.checkout(rnd), "checkout", 0, 500 * MS);
        s.runUntil(11 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("size", n);
        m.putAll(rec.summary(8));
        m.put("peakDbActive", db.peakActive());
        List<Object> timeline = new ArrayList<>();
        for (Map.Entry<Long, long[]> e : rec.timeline().entrySet()) {
            timeline.add(List.of(Stats.round((e.getKey() * 500 * MS - SEC) / 1e6, 1), e.getValue()[0] * 2,
                    e.getValue()[1] * 2));
        }
        m.put("timeline", timeline);
        return m;
    }

    static Map<String, Object> overload(String name, long timeout, PoolConfig.Fairness fairness, int rate,
                                        long deadline) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(41);
        DatabaseServer db = Common.db(s, c -> c.maxConnections = 1_000);
        PoolConfig pc = PoolConfig.fixed("app", 17);
        pc.acquireTimeoutMicros = timeout;
        pc.fairness = fairness;
        ConnectionPool pool = new ConnectionPool(db, pc, l -> { }).start();
        QueryRunner runner = new QueryRunner(db, pool, new QueryRunner.Options());
        Recorder rec = Common.openLoad(s, rnd, runner, SEC, 7 * SEC,
                t -> t < 4 * SEC ? rate : 2_000, () -> Common.checkout(rnd), "checkout",
                deadline, 0);
        long drained = -1;
        for (long t = 4 * SEC; t <= 30 * SEC; t += 10 * MS) {
            s.runUntil(t);
            if (drained < 0 && pool.pending() == 0) {
                drained = t;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", name);
        m.put("rate", rate);
        m.put("clientDeadlineMs", deadline / 1000);
        m.putAll(rec.summary(6));
        m.put("late", rec.late());
        m.put("rejectedOrTimedOut", pool.timeouts() + pool.rejected());
        m.put("peakQueue", pool.peakPending());
        m.put("drainedAtMs", (drained - 4 * SEC) / 1000);
        return m;
    }
}
