// Author: Animesh Kumar Dubey
package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.pool.app.Outcome;
import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.client.HttpEndpoint;
import com.tutorials.pool.core.Backoff;
import com.tutorials.pool.core.Hashing;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.core.Stats;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.wire.Query;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The building blocks: clock, back-off, hashing, statistics, the query runner and the
 * HTTP client pool model.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CoreTest {

    @Test
    void schedulerRunsTasksInTimeOrderAndTiesInSubmissionOrder() {
        Scheduler s = new Scheduler();
        List<String> order = new ArrayList<>();
        s.schedule(20, () -> order.add("c"));
        s.schedule(10, () -> order.add("a"));
        s.schedule(10, () -> order.add("b"));
        Scheduler.Timer t = s.schedule(15, () -> order.add("cancelled"));
        t.cancel();
        s.runUntil(100);
        assertEquals(List.of("a", "b", "c"), order);
        assertEquals(100, s.now());
    }

    @Test
    void backoffDoublesUpToTheCapAndJitterStaysBelowIt() {
        Backoff b = new Backoff(50_000, 2_000_000, true, false);
        SplittableRandom r = new SplittableRandom(1);
        assertEquals(50_000, b.delay(1, r));
        assertEquals(100_000, b.delay(2, r));
        assertEquals(1_600_000, b.delay(6, r));
        assertEquals(2_000_000, b.delay(20, r));
        Backoff j = Backoff.standard();
        for (int a = 1; a < 30; a++) {
            long d = j.delay(a, r);
            assertTrue(d >= 0 && d <= 2_000_000, "full jitter stays within [0, cap]: " + d);
        }
        assertEquals(10_000, Backoff.naive().delay(7, r));
    }

    @Test
    void hashingIsStableFnv1a() {
        assertEquals(0xcbf29ce484222325L & Long.MAX_VALUE, Hashing.hash("")); // FNV-1a, top bit cleared
        assertEquals(0xaf63dc4c8601ec8cL & Long.MAX_VALUE, Hashing.hash("a"));
        int slot = Hashing.slot("user-1", 64);
        assertTrue(slot >= 0 && slot < 64);
    }

    @Test
    void percentilesUseNearestRank() {
        Stats.Samples s = new Stats.Samples();
        for (int i = 1; i <= 100; i++) {
            s.add(i * 1_000L);
        }
        assertEquals(50.0, s.ms(0.50));
        assertEquals(99.0, s.ms(0.99));
        assertEquals(100.0, s.maxMs());
        assertEquals(1.24, Stats.round(1.235, 2));
    }

    @Test
    void runnerRetriesOnceOnABrokenConnectionAndFlushesThePool() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        PoolConfig c = Fixtures.fixed(3);
        c.reconnect = new Backoff(1_000, 1_000, false, false);
        ConnectionPool p = Fixtures.pool(db, c, null);
        QueryRunner runner = new QueryRunner(db, p, new QueryRunner.Options());
        s.runUntil(100_000);
        db.failover(0);
        Outcome[] o = new Outcome[1];
        runner.run("r", "test", Query.ping(), x -> o[0] = x);
        s.runUntil(200_000);
        assertTrue(o[0].ok(), String.valueOf(o[0]));
        assertEquals(2, o[0].attempts());
        assertEquals(1, p.flushes());
        assertEquals(6, p.created());
    }

    @Test
    void naiveRunnerReturnsTheBrokenConnectionError() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        ConnectionPool p = Fixtures.pool(db, Fixtures.fixed(3), null);
        QueryRunner runner = new QueryRunner(db, p, QueryRunner.Options.naive());
        s.runUntil(100_000);
        db.failover(0);
        Outcome[] o = new Outcome[1];
        runner.run("r", "test", Query.ping(), x -> o[0] = x);
        s.runUntil(200_000);
        assertEquals(Outcome.Status.BROKEN, o[0].status());
    }

    @Test
    void runnerWithoutAPoolOpensASessionPerQuery() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        QueryRunner runner = new QueryRunner(db, null, new QueryRunner.Options());
        Outcome[] o = new Outcome[1];
        runner.run("r", "test", Query.work(1_000, 1_000), x -> o[0] = x);
        s.runUntil(100_000);
        assertTrue(o[0].ok());
        assertEquals(5_500 + 2_000 + 500, o[0].totalMicros(), "connect, then the query and its round trip");
        assertEquals(1, db.accepted());
        assertEquals(0, db.connections(), "closed after use");
    }

    @Test
    void keepAliveSkipsTheTlsHandshake() {
        Scheduler s = new Scheduler();
        HttpEndpoint api = new HttpEndpoint(s, "api", 1_000, 2, 1_000);
        assertEquals(4_000, api.handshakeMicros()); // TCP + 2 TLS round trips at 1 ms, 1 ms CPU
        PoolConfig c = PoolConfig.fixed("http", 2);
        c.minIdle = 0;
        ConnectionPool p = new ConnectionPool(api, c, l -> { }).start();
        QueryRunner runner = new QueryRunner(api, p, new QueryRunner.Options());
        for (int i = 0; i < 50; i++) {
            runner.run("r" + i, "test", Query.call(2_000), x -> { });
            s.runUntil(s.now() + 20_000);
        }
        assertEquals(1, api.handshakes(), "one connection, reused 50 times");
        assertEquals(50, api.requests());
    }

    @Test
    void bugRetryReportedTheWholeRequestAsAcquireWait() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        PoolConfig c = Fixtures.fixed(1);
        c.acquireTimeoutMicros = 250_000;
        QueryRunner runner = new QueryRunner(db, Fixtures.pool(db, c, null), new QueryRunner.Options());
        s.runUntil(100_000);
        Outcome[] o = new Outcome[1];
        runner.run("r", "test", Query.work(1_000, 5_000_000), x -> o[0] = x);
        s.runUntil(1_000_000); // the statement has run for 0.9 s
        db.failover(60_000_000);
        s.runUntil(3_000_000);
        assertEquals(Outcome.Status.ACQUIRE_TIMEOUT, o[0].status());
        assertEquals(2, o[0].attempts());
        assertEquals(250_000, o[0].waitMicros(), "only the retry waited for a connection");
        assertTrue(o[0].totalMicros() > 1_100_000, "the request itself took longer: " + o[0].totalMicros());
    }

    @Test
    void bugClosedPoolWasReportedAsABusyFailFastPool() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        ConnectionPool p = Fixtures.pool(db, Fixtures.fixed(1), null);
        s.runUntil(100_000);
        p.close();
        Outcome[] o = new Outcome[1];
        new QueryRunner(db, p, new QueryRunner.Options()).run("r", "test", Query.ping(), x -> o[0] = x);
        assertEquals(Outcome.Status.REJECTED, o[0].status());
        assertEquals("the pool is closed", o[0].detail());
    }
}
