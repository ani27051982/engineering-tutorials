// Author: Animesh Kumar Dubey
package com.tutorials.pool.examples;

import static com.tutorials.pool.examples.Common.MS;
import static com.tutorials.pool.examples.Common.SEC;
import static com.tutorials.pool.examples.Common.f;
import static com.tutorials.pool.examples.Common.map;

import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.client.HttpEndpoint;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.sim.Recorder;
import com.tutorials.pool.wire.Query;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Worked example 1: connect per request versus a pool, for a database and for an HTTP
 * client.
 *
 * @author Animesh Kumar Dubey
 */
public final class PoolVsNoPool {

    private PoolVsNoPool() {
    }

    /** @return the golden data */
    public static Map<String, Object> run() {
        List<String> summary = new ArrayList<>();
        List<Object> db = new ArrayList<>();
        long setup = new com.tutorials.pool.db.DbConfig().setupMicros();
        summary.add(f("Opening one session costs %.1f ms on an idle server (TCP 1 RTT, TLS 2 RTT, auth 2 RTT at "
                + "0.5 ms, backend start 3 ms); the query itself 2.5 ms.", setup / 1000.0));
        summary.add("database: max_connections 100, 10 MB per session, 4 session starts at a time; 5 s of "
                + "Poisson load");
        summary.add(f("%-20s %6s %6s %6s %8s %8s %8s %6s %9s %8s %7s", "config", "req/s", "ok", "errors",
                "p50 ms", "p99 ms", "opened", "peak", "starting", "peak MB", "refused"));
        for (int rate : new int[] {1_000, 4_000}) {
            for (boolean pooled : new boolean[] {false, true}) {
                Map<String, Object> r = dbRun(rate, pooled);
                db.add(r);
                summary.add(f("%-20s %6d %6d %6d %8.2f %8.2f %8d %6d %9d %8d %7d", r.get("config"), rate,
                        r.get("ok"), r.get("errors"), r.get("p50Ms"), r.get("p99Ms"), r.get("sessionsOpened"),
                        r.get("peakSessions"), r.get("peakStartupQueue"), r.get("peakMemoryMb"), r.get("refused")));
            }
        }
        List<Object> http = new ArrayList<>();
        summary.add("HTTP client, 500 requests/s for 4 s, server time 2 ms, TLS 1.3:");
        summary.add(f("%-40s %8s %8s %8s %11s %9s", "config", "p50 ms", "p99 ms", "errors", "handshakes",
                "peak conns"));
        Object[][] cases = {
            {"same region (1 ms RTT), no keep-alive", 1_000L, 0},
            {"same region, keep-alive, max 20/route", 1_000L, 20},
            {"same region, keep-alive, max 2/route", 1_000L, 2},
            {"cross region (60 ms RTT), no keep-alive", 60_000L, 0},
            {"cross region, keep-alive, max 20/route", 60_000L, 20},
            {"cross region, keep-alive, max 64/route", 60_000L, 64},
        };
        for (Object[] c : cases) {
            Map<String, Object> r = httpRun((String) c[0], (Long) c[1], (Integer) c[2]);
            http.add(r);
            summary.add(f("%-40s %8.2f %8.2f %8d %11d %9d", c[0], r.get("p50Ms"), r.get("p99Ms"), r.get("errors"),
                    r.get("handshakes"), r.get("peakConnections")));
        }
        return map("scenario", "pool_vs_no_pool", "setupMs", setup / 1000.0, "database", db, "httpClient", http,
                "summary", summary);
    }

    private static Map<String, Object> dbRun(int rate, boolean pooled) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(11);
        DatabaseServer db = Common.db(s, c -> c.maxConnections = 100);
        ConnectionPool pool = null;
        if (pooled) {
            pool = new ConnectionPool(db, PoolConfig.fixed("app", 17), line -> { }).start();
        }
        QueryRunner runner = new QueryRunner(db, pool, new QueryRunner.Options());
        long from = SEC;
        long to = 6 * SEC;
        Recorder rec = Common.openLoad(s, rnd, runner, from, to, t -> rate, () -> Common.checkout(rnd), "checkout",
                0, 0);
        long[] peakMem = new long[1];
        for (long t = 0; t < to + 2 * SEC; t += 10 * MS) {
            s.runUntil(t);
            peakMem[0] = Math.max(peakMem[0], db.memoryBytes());
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", (pooled ? "pool of 17" : "connect per request") + "");
        m.put("rate", rate);
        m.putAll(rec.summary(5));
        m.put("sessionsOpened", db.accepted());
        m.put("peakSessions", db.peakConnections());
        m.put("peakMemoryMb", Common.mb(peakMem[0]));
        m.put("refused", db.refusedTooMany());
        m.put("peakStartupQueue", db.peakStartupQueue());
        return m;
    }

    private static Map<String, Object> httpRun(String name, long rtt, int maxPerRoute) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(13);
        HttpEndpoint ep = new HttpEndpoint(s, "payments:443", rtt, 1, 1_000);
        ConnectionPool pool = null;
        if (maxPerRoute > 0) {
            PoolConfig pc = PoolConfig.fixed("http", maxPerRoute);
            pc.minIdle = 0; // open on demand, keep alive afterwards
            pc.acquireTimeoutMicros = SEC;
            pc.maxConcurrentCreates = maxPerRoute;
            pool = new ConnectionPool(ep, pc, line -> { }).start();
        }
        QueryRunner.Options o = new QueryRunner.Options();
        o.connectTimeoutMicros = 5 * SEC;
        QueryRunner runner = new QueryRunner(ep, pool, o);
        Recorder rec = Common.openLoad(s, rnd, runner, 0, 4 * SEC, t -> 500, () -> Query.call(2 * MS), "http", 0, 0);
        s.runUntil(10 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", name);
        m.put("rttMs", rtt / 1000.0);
        m.put("maxPerRoute", maxPerRoute);
        m.putAll(rec.summary(4));
        m.put("handshakes", ep.handshakes());
        m.put("peakConnections", ep.peakOpen());
        return m;
    }
}
