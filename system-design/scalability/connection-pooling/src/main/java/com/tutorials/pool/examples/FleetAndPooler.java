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
import com.tutorials.pool.pooler.ExternalPooler;
import com.tutorials.pool.sim.Arrivals;
import com.tutorials.pool.sim.Recorder;
import com.tutorials.pool.wire.Backend;
import com.tutorials.pool.wire.Conn;
import com.tutorials.pool.wire.Query;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Worked example 4: many application instances against one database, the external pooler
 * that fixes it and what the pooler breaks, and separate pools per workload (bulkhead).
 *
 * @author Animesh Kumar Dubey
 */
public final class FleetAndPooler {

    private FleetAndPooler() {
    }

    /** @return the golden data */
    public static Map<String, Object> run() {
        List<String> summary = new ArrayList<>();
        summary.add("50 instances * pool 20 = 1,000 connections wanted; database max_connections 500; 4,000 "
                + "requests/s for 6 s with a burst to 8,000/s from 3 s to 4 s; clients give up after 1 s:");
        summary.add(f("%-28s %8s %8s %7s %9s %9s %8s %8s %10s", "setup", "sessions", "refused", "db MB",
                "db active", "goodput/s", "errors", "p99 ms", "wait p99"));
        List<Object> fleet = new ArrayList<>();
        for (String setup : new String[] {"direct, pool 20", "direct, pool 5", "pooler, 20 server sessions"}) {
            Map<String, Object> r = fleet(setup);
            fleet.add(r);
            summary.add(f("%-28s %8d %8d %7d %9d %9.1f %8d %8.2f %10.2f", setup, r.get("dbSessions"), r.get("refused"),
                    r.get("dbMemoryMb"), r.get("peakDbActive"), r.get("goodputPerSec"), r.get("errors"),
                    r.get("p99Ms"), r.get("waitP99Ms")));
        }

        summary.add("What transaction pooling breaks: 100 clients, 10 server sessions; each client sets its time "
                + "zone and prepares its statement once, then 20 rounds of SHOW and EXECUTE, about 20 ms apart:");
        summary.add(f("%-34s %15s %15s %12s %14s", "pooler mode", "wrong setting", "missing stmt", "re-prepares",
                "makespan ms"));
        List<Object> breaks = new ArrayList<>();
        Object[][] modes = {
            {"transaction", ExternalPooler.Mode.TRANSACTION, false},
            {"transaction + prepared tracking", ExternalPooler.Mode.TRANSACTION, true},
            {"session", ExternalPooler.Mode.SESSION, false},
        };
        for (Object[] mode : modes) {
            Map<String, Object> r = sessionState((String) mode[0], (ExternalPooler.Mode) mode[1], (Boolean) mode[2]);
            breaks.add(r);
            summary.add(f("%-34s %15s %15s %12d %14.1f", mode[0], r.get("wrongSettings") + " of " + r.get("shows"),
                    r.get("missingStatements") + " of " + r.get("executes"), r.get("rePrepares"),
                    r.get("makespanMs")));
        }

        summary.add("Bulkhead: checkout 2,000/s (2.5 ms) and reports (10 ms CPU + 400 ms I/O) at 5/s, 60/s from "
                + "2 s to 4 s:");
        summary.add(f("%-28s %10s %12s %12s %10s %12s", "pools", "checkout ok", "checkout err", "checkout p99",
                "reports ok", "reports err"));
        List<Object> bulk = new ArrayList<>();
        for (boolean split : new boolean[] {false, true}) {
            Map<String, Object> r = bulkhead(split);
            bulk.add(r);
            Map<?, ?> c = (Map<?, ?>) r.get("checkout");
            Map<?, ?> rp = (Map<?, ?>) r.get("reports");
            summary.add(f("%-28s %10s %12s %12.2f %10s %12s", r.get("config"), c.get("ok"), c.get("errors"),
                    c.get("p99Ms"), rp.get("ok"), rp.get("errors")));
        }
        return map("scenario", "fleet_and_pooler", "fleet", fleet, "transactionPooling", breaks, "bulkhead", bulk,
                "summary", summary);
    }

    static Map<String, Object> fleet(String setup) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(91);
        DatabaseServer db = Common.db(s, c -> c.maxConnections = 500);
        Backend target = db;
        ExternalPooler pooler = null;
        if (setup.startsWith("pooler")) {
            pooler = new ExternalPooler(db, "pgbouncer", ExternalPooler.Mode.TRANSACTION, 20, 10_000, 200, false,
                    l -> { });
            target = pooler;
        }
        int size = setup.contains("pool 5") ? 5 : 20;
        if (pooler != null) {
            s.runUntil(SEC); // the pooler's own sessions open first
        }
        List<QueryRunner> fleet = new ArrayList<>();
        List<ConnectionPool> pools = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            PoolConfig pc = PoolConfig.fixed("app-" + i, size);
            pc.seed = 200 + i;
            ConnectionPool p = new ConnectionPool(target, pc, l -> { }).start();
            pools.add(p);
            fleet.add(new QueryRunner(target, p, new QueryRunner.Options()));
        }
        Recorder rec = new Recorder(SEC, 0);
        Arrivals.poisson(s, rnd, 2 * SEC, 8 * SEC, Arrivals.burst(4_000, 8_000, 3 * SEC, 4 * SEC), seq -> {
            long start = s.now();
            fleet.get((int) (seq % fleet.size())).run("req-" + seq, "checkout", Common.checkout(rnd),
                    o -> rec.record(start, o));
        });
        s.runUntil(2 * SEC);
        int empty = 0;
        for (ConnectionPool p : pools) {
            if (p.total() == 0) {
                empty++;
            }
        }
        long mem = db.memoryBytes();
        int sessions = db.connections();
        s.runUntil(12 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("setup", setup);
        m.put("wanted", 50 * size);
        m.put("dbSessions", sessions);
        m.put("refused", db.refusedTooMany());
        m.put("emptyPools", empty);
        m.put("dbMemoryMb", Common.mb(mem));
        m.put("peakDbActive", db.peakActive());
        if (pooler != null) {
            m.put("poolerClients", pooler.peakClients());
        }
        m.putAll(rec.summary(6));
        return m;
    }

    static Map<String, Object> sessionState(String name, ExternalPooler.Mode mode, boolean track) {
        Scheduler s = new Scheduler();
        DatabaseServer db = Common.db(s, c -> { });
        ExternalPooler pooler = new ExternalPooler(db, "pgbouncer", mode, 10, 10_000, 200, track, l -> { });
        SplittableRandom rnd = new SplittableRandom(111);
        s.runUntil(SEC);
        long[] shows = new long[1];
        long[] wrong = new long[1];
        long[] executes = new long[1];
        long[] missing = new long[1];
        long[] finished = new long[1];
        for (int i = 0; i < 100; i++) {
            String zone = "zone-" + i;
            String stmt = "get_cart_" + i;
            pooler.open(conn -> pooler.execute(conn, Query.set("TimeZone", zone),
                    r1 -> pooler.execute(conn, Query.prepare(stmt),
                            r2 -> rounds(pooler, conn, zone, stmt, 20, shows, wrong, executes, missing, rnd, () -> {
                                pooler.close(conn);
                                finished[0] = Math.max(finished[0], s.now());
                            }))), why -> { });
        }
        s.runUntil(60 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", name);
        m.put("shows", shows[0]);
        m.put("wrongSettings", wrong[0]);
        m.put("executes", executes[0]);
        m.put("missingStatements", missing[0]);
        m.put("rePrepares", pooler.rePrepares());
        m.put("serverSessions", db.peakConnections());
        m.put("makespanMs", Stats.round((finished[0] - SEC) / 1000.0, 1));
        return m;
    }

    private static void rounds(ExternalPooler p, Conn c, String zone, String stmt, int left, long[] shows,
                               long[] wrong, long[] executes, long[] missing, SplittableRandom rnd, Runnable done) {
        if (left == 0) {
            done.run();
            return;
        }
        p.execute(c, Query.show("TimeZone"), r1 -> {
            shows[0]++;
            if (!zone.equals(r1.value())) {
                wrong[0]++;
            }
            p.execute(c, Query.execute(stmt), r2 -> {
                executes[0]++;
                if (!r2.ok()) {
                    missing[0]++;
                }
                // the application does other work between transactions
                p.scheduler().schedule(Common.exp(rnd, 20 * MS), () -> rounds(p, c, zone, stmt, left - 1, shows,
                        wrong, executes, missing, rnd, done));
            });
        });
    }

    static Map<String, Object> bulkhead(boolean split) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(101);
        DatabaseServer db = Common.db(s, c -> { });
        QueryRunner checkout;
        QueryRunner reports;
        if (split) {
            PoolConfig cp = PoolConfig.fixed("checkout", 16);
            PoolConfig rp = PoolConfig.fixed("reports", 4);
            rp.acquireTimeoutMicros = 2 * SEC;
            checkout = new QueryRunner(db, new ConnectionPool(db, cp, l -> { }).start(), new QueryRunner.Options());
            reports = new QueryRunner(db, new ConnectionPool(db, rp, l -> { }).start(), new QueryRunner.Options());
        } else {
            ConnectionPool shared = new ConnectionPool(db, PoolConfig.fixed("shared", 20), l -> { }).start();
            checkout = new QueryRunner(db, shared, new QueryRunner.Options());
            reports = checkout;
        }
        Recorder c = Common.openLoad(s, rnd, checkout, SEC, 6 * SEC, t -> 2_000, () -> Common.checkout(rnd),
                "checkout", 0, 0);
        SplittableRandom rr = new SplittableRandom(102);
        Recorder r = Common.openLoad(s, rr, reports, SEC, 6 * SEC, Arrivals.burst(5, 60, 3 * SEC, 5 * SEC),
                () -> Query.work(Common.exp(rr, 10 * MS), Common.exp(rr, 400 * MS)), "reports", 0, 0);
        s.runUntil(12 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", split ? "split: checkout 16, reports 4" : "shared pool of 20");
        m.put("checkout", c.summary(5));
        m.put("reports", r.summary(5));
        m.put("checkoutTimeouts", c.count(Outcome.Status.ACQUIRE_TIMEOUT));
        return m;
    }
}
