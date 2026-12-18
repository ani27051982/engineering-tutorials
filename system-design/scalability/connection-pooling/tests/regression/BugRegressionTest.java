// Author: Animesh Kumar Dubey
package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions: each test is a bug that pooling code or configuration really has in
 * production, reproduced by a worked example, with the fix next to it. The name says the
 * bug; the assertions check that the buggy setup still shows it and the fix still cures it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static Map<?, ?> m(Object o) {
        return (Map<?, ?>) o;
    }

    private static List<?> l(Object o) {
        return (List<?>) o;
    }

    private static long n(Object o) {
        return ((Number) o).longValue();
    }

    private static double d(Object o) {
        return ((Number) o).doubleValue();
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            return x.doubleValue() == y.doubleValue();
        }
        return a.equals(b);
    }

    private static Map<?, ?> row(List<?> rows, String key, Object value) {
        return rows.stream().map(BugRegressionTest::m).filter(r -> same(value, r.get(key))).findFirst()
                .orElseThrow(() -> new AssertionError("no row " + key + "=" + value));
    }

    @Test
    void bugConnectPerRequestRanOutOfSessionStartsAt4000PerSecond() {
        List<?> rows = l(GoldenScenarios.cached("pool_vs_no_pool").get("database"));
        Map<?, ?> direct = m(rows.get(2));
        Map<?, ?> pooled = m(rows.get(3));
        assertEquals("connect per request", direct.get("config"));
        assertTrue(n(direct.get("errors")) > 5_000, "connect per request fails under load: " + direct);
        assertEquals(0L, n(pooled.get("errors")));
        assertTrue(d(pooled.get("p99Ms")) < d(direct.get("p50Ms")));
    }

    @Test
    void bugPoolLargerThanDatabaseCoresCollapsedUnderBurst() {
        Map<?, ?> s = GoldenScenarios.cached("sizing_and_waiting");
        List<?> open = l(s.get("openLoop"));
        assertEquals(0L, n(row(open, "size", 17L).get("errors")));
        assertTrue(n(row(open, "size", 128L).get("errors")) > 10_000);
        List<?> closed = l(s.get("closedLoop"));
        double best = d(row(closed, "size", n(s.get("bestSize"))).get("throughputPerSec"));
        assertTrue(d(row(closed, "size", 256L).get("throughputPerSec")) < best / 4);
        assertTrue(Math.abs(n(s.get("bestSize")) - n(s.get("formula"))) <= 4, "the formula lands near the peak");
    }

    @Test
    void bugUnboundedWaitServedRequestsAfterClientGaveUp() {
        List<?> rows = l(GoldenScenarios.cached("sizing_and_waiting").get("acquireTimeout"));
        Map<?, ?> unbounded = row(rows, "config", "unbounded");
        Map<?, ?> failFast = row(rows, "config", "fail fast (0)");
        assertTrue(n(unbounded.get("late")) > 5_000, "work done for clients that had left: " + unbounded.get("late"));
        assertEquals(0L, n(failFast.get("late")));
        assertTrue(n(failFast.get("ok")) > n(unbounded.get("ok")));
    }

    @Test
    void bugFifoQueueServedOnlyRequestsWhoseClientsHadGivenUp() {
        List<?> rows = l(GoldenScenarios.cached("sizing_and_waiting").get("fairness"));
        Map<?, ?> fifo = m(rows.get(2));
        Map<?, ?> lifo = m(rows.get(3));
        assertEquals("FIFO", fifo.get("config"));
        assertEquals(9000L, n(fifo.get("rate")));
        assertTrue(n(lifo.get("ok")) > n(fifo.get("ok")) * 3 / 2, "LIFO keeps more requests inside the deadline");
        assertTrue(d(lifo.get("p50Ms")) < d(fifo.get("p50Ms")) / 10);
    }

    @Test
    void bugLeakedConnectionExhaustedPool() {
        Map<?, ?> leak = m(GoldenScenarios.cached("lifecycle").get("leak"));
        Map<?, ?> buggy = m(leak.get("buggy"));
        Map<?, ?> fixed = m(leak.get("fixed"));
        assertEquals(10L, n(buggy.get("leaked")));
        assertTrue(n(buggy.get("acquireTimeouts")) > 1_000);
        assertNotNull(buggy.get("exhaustedAtSec"));
        assertTrue(buggy.get("firstWarning").toString().contains("OrderExport.exportCsv(OrderExport.java:42)"));
        assertTrue(buggy.get("firstWarning").toString().contains("\"requestId\":\"req-"));
        assertEquals(0L, n(fixed.get("leaked")));
        assertEquals(0L, n(fixed.get("acquireTimeouts")));
        assertNull(fixed.get("exhaustedAtSec"));
    }

    @Test
    void bugNoJitterReconnectsEveryLifetimeTogether() {
        List<?> rows = l(GoldenScenarios.cached("lifecycle").get("maxLifetime"));
        Map<?, ?> none = row(rows, "jitterPct", 0.0);
        Map<?, ?> ten = row(rows, "jitterPct", 10.0);
        long peakNone = l(none.get("cycles")).stream().mapToLong(c -> n(m(c).get("maxOpensPer100ms"))).max()
                .orElseThrow();
        long peakTen = l(ten.get("cycles")).stream().mapToLong(c -> n(m(c).get("maxOpensPer100ms"))).max()
                .orElseThrow();
        assertTrue(peakNone > 2 * peakTen, "without jitter every expiry lands together: " + peakNone + " " + peakTen);
        assertTrue(n(none.get("smallestPool")) < n(ten.get("smallestPool")));
    }

    @Test
    void bugFirewallDroppedIdleConnectionsWithoutKeepalive() {
        List<?> rows = l(GoldenScenarios.cached("lifecycle").get("validation"));
        assertTrue(n(row(rows, "validation", "NONE").get("errors")) > 0);
        assertEquals(0L, n(row(rows, "validation", "ON_BORROW").get("errors")));
        Map<?, ?> keepalive = row(rows, "validation", "KEEPALIVE");
        assertEquals(0L, n(keepalive.get("errors")));
        assertEquals(0L, n(keepalive.get("silentDrops")));
    }

    @Test
    void bugFleetOfPoolsExceededDatabaseMaxConnections() {
        List<?> rows = l(GoldenScenarios.cached("fleet_and_pooler").get("fleet"));
        Map<?, ?> direct = row(rows, "setup", "direct, pool 20");
        Map<?, ?> pooler = row(rows, "setup", "pooler, 20 server sessions");
        assertEquals(1000L, n(direct.get("wanted")));
        assertEquals(500L, n(direct.get("dbSessions")));
        assertTrue(n(direct.get("refused")) > 0);
        assertEquals(0L, n(pooler.get("errors")));
        assertEquals(20L, n(pooler.get("dbSessions")));
    }

    @Test
    void bugTransactionPoolerLostSessionSettings() {
        List<?> rows = l(GoldenScenarios.cached("fleet_and_pooler").get("transactionPooling"));
        Map<?, ?> tx = row(rows, "mode", "transaction");
        Map<?, ?> tracked = row(rows, "mode", "transaction + prepared tracking");
        Map<?, ?> session = row(rows, "mode", "session");
        assertTrue(n(tx.get("wrongSettings")) > 1_000);
        assertTrue(n(tx.get("missingStatements")) > 1_000);
        assertEquals(0L, n(tracked.get("missingStatements")));
        assertTrue(n(tracked.get("wrongSettings")) > 1_000, "tracking fixes statements, not SET");
        assertEquals(0L, n(session.get("wrongSettings")));
        assertTrue(d(session.get("makespanMs")) > 3 * d(tx.get("makespanMs")), "session mode does not multiplex");
    }

    @Test
    void bugSharedPoolLetReportsStarveCheckout() {
        List<?> rows = l(GoldenScenarios.cached("fleet_and_pooler").get("bulkhead"));
        Map<?, ?> shared = m(rows.get(0));
        Map<?, ?> split = m(rows.get(1));
        assertTrue(n(m(shared.get("checkout")).get("errors")) > 100);
        assertEquals(0L, n(m(split.get("checkout")).get("errors")));
    }

    @Test
    void bugStaleConnectionsAfterFailoverFailedRequests() {
        List<?> rows = l(GoldenScenarios.cached("failover").get("staleConnections"));
        for (Object o : rows) {
            Map<?, ?> r = m(o);
            boolean naive = r.get("config").toString().startsWith("naive");
            if (naive) {
                assertTrue(n(r.get("broken")) > 0, r.toString());
            } else {
                assertEquals(0L, n(r.get("broken")), r.toString());
                assertTrue(n(r.get("flushes")) > 0);
            }
        }
    }

    @Test
    void bugReconnectLoopWithoutBackoffStormedNewPrimary() {
        List<?> rows = l(GoldenScenarios.cached("failover").get("reconnectStorm"));
        Map<?, ?> naive = m(rows.get(0));
        Map<?, ?> backoff = m(rows.get(1));
        assertNull(naive.get("allPoolsFullAtSec"), "the storm keeps the startup queue full");
        assertNotNull(backoff.get("allPoolsFullAtSec"));
        assertTrue(n(naive.get("connectAttempts")) > 100 * n(backoff.get("connectAttempts")));
        assertEquals(0L, n(backoff.get("wastedConnects")));
        assertTrue(d(backoff.get("goodputPerSec")) > 2 * d(naive.get("goodputPerSec")));
    }

    @Test
    void bugReadFromReplicaMissedOwnWrite() {
        Map<?, ?> s = GoldenScenarios.cached("shards_and_replicas");
        List<?> rows = l(s.get("readYourWrites"));
        assertTrue(n(row(rows, "mode", "REPLICA").get("staleReads")) > 1_000);
        Map<?, ?> ryw = row(rows, "mode", "READ_YOUR_WRITES");
        assertEquals(0L, n(ryw.get("staleReads")));
        assertTrue(d(ryw.get("replicaSharePct")) > 0, "reads that can use the replica still do");
        Map<?, ?> rebalance = m(m(s.get("skew")).get("rebalance"));
        assertEquals(n(rebalance.get("readsAfterMove")), n(rebalance.get("readsFound")),
                "no user lost rows when slots moved");
    }
}
