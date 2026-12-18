// Author: Animesh Kumar Dubey
package com.tutorials.pool.examples;

import static com.tutorials.pool.examples.Common.MS;
import static com.tutorials.pool.examples.Common.SEC;
import static com.tutorials.pool.examples.Common.f;
import static com.tutorials.pool.examples.Common.map;

import com.tutorials.pool.app.Outcome;
import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.core.Backoff;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.core.Stats;
import com.tutorials.pool.db.DatabaseServer;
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
 * Worked example 5: a database failover. Every pooled connection is dead at once and the
 * pool does not know until it uses one; then every pool in the fleet reconnects to the new
 * primary at the same moment.
 *
 * @author Animesh Kumar Dubey
 */
public final class Failover {

    private Failover() {
    }

    /** @return the golden data */
    public static Map<String, Object> run() {
        List<String> summary = new ArrayList<>();
        summary.add("Stale connections: one instance, pool 17, 3,000 requests/s; the primary fails over at 3 s:");
        summary.add(f("%-40s %8s %7s %9s %10s %9s %10s %11s", "config", "downtime", "broken", "timeouts",
                "attempts", "retried", "recovered", "flushes"));
        List<Object> stale = new ArrayList<>();
        for (long down : new long[] {0, 500 * MS}) {
            for (boolean fixed : new boolean[] {false, true}) {
                Map<String, Object> r = stale(down, fixed);
                stale.add(r);
                summary.add(f("%-40s %8s %7d %9d %10d %9d %10s %11d", r.get("config"), (down / 1000) + " ms",
                        r.get("broken"), r.get("acquireTimeouts"), r.get("connectAttempts"), r.get("retried"),
                        r.get("recoveredAfterMs") + " ms", r.get("flushes")));
            }
        }
        summary.add("Reconnect storm: 50 instances * pool 20 = 1,000 sessions, 2,000 requests/s; the new primary "
                + "is down for 1 s and then starts 4 sessions at a time (3 ms CPU each); connect timeout 250 ms:");
        summary.add(f("%-50s %9s %8s %8s %8s %13s %12s %8s", "reconnect policy", "attempts", "refused", "wasted",
                "queue", "all pools full", "errors 3-9 s", "goodput"));
        List<Object> storm = new ArrayList<>();
        for (boolean fixed : new boolean[] {false, true}) {
            Map<String, Object> r = storm(fixed);
            storm.add(r);
            summary.add(f("%-50s %9d %8d %8d %8d %13s %12d %8.1f", r.get("config"), r.get("connectAttempts"),
                    r.get("refused"), r.get("wastedConnects"), r.get("peakStartupQueue"),
                    r.get("allPoolsFullAtSec") == null ? "never" : r.get("allPoolsFullAtSec") + " s",
                    r.get("errorsDuring"), r.get("goodputPerSec")));
        }
        return map("scenario", "failover", "staleConnections", stale, "reconnectStorm", storm, "summary", summary);
    }

    static Map<String, Object> stale(long down, boolean fixed) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(121);
        DatabaseServer db = Common.db(s, c -> { });
        PoolConfig pc = PoolConfig.fixed("app", 17);
        pc.reconnect = fixed ? Backoff.standard() : Backoff.naive();
        ConnectionPool pool = new ConnectionPool(db, pc, l -> { }).start();
        QueryRunner runner = new QueryRunner(db, pool, fixed ? new QueryRunner.Options() : QueryRunner.Options.naive());
        Recorder rec = Common.openLoad(s, rnd, runner, SEC, 7 * SEC, t -> 3_000, () -> Common.checkout(rnd),
                "checkout", 0, 10 * MS);
        s.at(3 * SEC, () -> db.failover(down));
        s.runUntil(9 * SEC);
        long lastBad = 3 * SEC;
        for (Map.Entry<Long, long[]> e : rec.timeline().entrySet()) {
            if (e.getValue()[1] > 0) {
                lastBad = Math.max(lastBad, (e.getKey() + 1) * 10 * MS);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", fixed ? "flush + retry once + back-off" : "naive (no flush, no retry, 10 ms loop)");
        m.put("downtimeMs", down / 1000);
        m.put("requests", rec.total());
        m.put("broken", rec.count(Outcome.Status.BROKEN));
        m.put("acquireTimeouts", rec.count(Outcome.Status.ACQUIRE_TIMEOUT));
        m.put("errors", rec.errors());
        m.put("retried", rec.retried());
        m.put("connectAttempts", pool.connectAttempts() - 17);
        m.put("flushes", pool.flushes());
        m.put("recoveredAfterMs", (lastBad - 3 * SEC) / 1000);
        m.put("p99Ms", rec.latency().ms(0.99));
        return m;
    }

    static Map<String, Object> storm(boolean fixed) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(131);
        DatabaseServer db = Common.db(s, c -> c.maxConnections = 1_200);
        List<QueryRunner> fleet = new ArrayList<>();
        List<ConnectionPool> pools = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            PoolConfig pc = PoolConfig.fixed("app-" + i, 20);
            pc.seed = 300 + i;
            pc.connectTimeoutMicros = 250 * MS;
            pc.reconnect = fixed ? Backoff.standard() : Backoff.naive();
            pc.maxConcurrentCreates = fixed ? 2 : 20;
            ConnectionPool p = new ConnectionPool(db, pc, l -> { }).start();
            pools.add(p);
            fleet.add(new QueryRunner(db, p, fixed ? new QueryRunner.Options() : QueryRunner.Options.naive()));
        }
        s.runUntil(2 * SEC);
        Recorder rec = new Recorder(SEC, 0);
        Recorder during = new Recorder(SEC, 0);
        Arrivals.poisson(s, rnd, 2 * SEC, 10 * SEC, t -> 2_000, seq -> {
            long start = s.now();
            fleet.get((int) (seq % fleet.size())).run("req-" + seq, "checkout", Common.checkout(rnd), o -> {
                rec.record(start, o);
                if (start >= 3 * SEC && start < 9 * SEC) {
                    during.record(start, o);
                }
            });
        });
        s.at(3 * SEC, () -> {
            db.failover(SEC);
            db.resetPeaks();
        });
        long attemptsBefore = 0;
        for (ConnectionPool p : pools) {
            attemptsBefore += p.connectAttempts();
        }
        long refusedBefore = db.refusedDown() + db.refusedTooMany();
        Long full = null;
        for (long t = 3 * SEC; t <= 12 * SEC; t += 10 * MS) {
            s.runUntil(t);
            if (full == null && t > 3 * SEC) {
                boolean all = true;
                for (ConnectionPool p : pools) {
                    if (p.total() < 20) {
                        all = false;
                        break;
                    }
                }
                if (all) {
                    full = t;
                }
            }
        }
        long attempts = -attemptsBefore;
        long wasted = 0;
        for (ConnectionPool p : pools) {
            attempts += p.connectAttempts();
            wasted += p.wastedConnects();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", fixed ? "back-off 50 ms to 2 s, full jitter, 2 at a time"
                : "fixed 10 ms retry, 20 at a time");
        m.put("connectAttempts", attempts);
        m.put("refused", db.refusedDown() + db.refusedTooMany() - refusedBefore);
        m.put("wastedConnects", wasted);
        m.put("peakStartupQueue", db.peakStartupQueue());
        m.put("allPoolsFullAtSec", full == null ? null : Stats.round((full - 3 * SEC) / 1e6, 2));
        m.put("errorsDuring", during.errors());
        m.put("goodputPerSec", Stats.round(rec.good() / 8.0, 1));
        m.put("p99Ms", rec.latency().ms(0.99));
        return m;
    }
}
