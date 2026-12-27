// Author: Animesh Kumar Dubey
package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static unit.Fixtures.MS;
import static unit.Fixtures.SEC;

import com.tutorials.pool.core.Backoff;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.Failure;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.wire.Query;
import com.tutorials.pool.wire.QueryResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The pool on its own: filling, borrowing, waiting, fairness, leaks, lifetimes, idle
 * timeout, validation and flushing. Everything runs on a virtual clock.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PoolTest {

    @Test
    void fillsToItsSizeAtStartAndOpensNoMore() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        ConnectionPool p = Fixtures.pool(db, Fixtures.fixed(6), null);
        s.runUntil(200 * MS);
        assertEquals(6, p.total());
        assertEquals(6, p.idle());
        assertEquals(6, db.connections());
        for (int i = 0; i < 100; i++) {
            Fixtures.Borrow b = Fixtures.borrow(s, p, "r" + i);
            assertNotNull(b.lease, "an idle connection is handed out at once");
            b.lease.close();
        }
        assertEquals(6, p.created());
    }

    @Test
    void openingASessionCostsTheHandshakesAndTheBackendStart() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        assertEquals(5_500, db.config().setupMicros()); // 0.5 ms * (1 + 2 + 2) + 3 ms
        long[] openedAt = {-1};
        db.open(c -> openedAt[0] = s.now(), e -> { });
        s.runUntil(SEC);
        assertEquals(5_500, openedAt[0]);
    }

    @Test
    void waiterTimesOutAfterTheAcquireTimeout() {
        Scheduler s = new Scheduler();
        PoolConfig c = Fixtures.fixed(1);
        c.acquireTimeoutMicros = 250 * MS;
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), c, null);
        s.runUntil(100 * MS);
        Fixtures.Borrow held = Fixtures.borrow(s, p, "holder");
        long start = s.now();
        Fixtures.Borrow waiter = Fixtures.borrow(s, p, "waiter");
        assertEquals(1, p.pending());
        s.runUntil(start + SEC);
        assertEquals(Failure.TIMEOUT, waiter.failure);
        assertEquals(start + 250 * MS, waiter.at);
        assertEquals(1, p.timeouts());
        assertEquals(0, p.pending());
        held.lease.close();
    }

    @Test
    void failFastRejectsAtOnceWhenNothingIsIdle() {
        Scheduler s = new Scheduler();
        PoolConfig c = Fixtures.fixed(1);
        c.acquireTimeoutMicros = 0;
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), c, null);
        s.runUntil(100 * MS);
        Fixtures.Borrow held = Fixtures.borrow(s, p, "holder");
        Fixtures.Borrow second = Fixtures.borrow(s, p, "second");
        assertEquals(Failure.REJECTED, second.failure);
        assertEquals(1, p.rejected());
        held.lease.close();
    }

    @Test
    void waitingForeverNeverTimesOut() {
        Scheduler s = new Scheduler();
        PoolConfig c = Fixtures.fixed(1);
        c.acquireTimeoutMicros = Long.MAX_VALUE;
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), c, null);
        s.runUntil(100 * MS);
        Fixtures.Borrow held = Fixtures.borrow(s, p, "holder");
        Fixtures.Borrow waiter = Fixtures.borrow(s, p, "waiter");
        s.runUntil(60 * SEC);
        assertNull(waiter.lease);
        assertNull(waiter.failure);
        held.lease.close();
        assertNotNull(waiter.lease);
        assertEquals(60 * SEC - 100 * MS, waiter.lease.waitedMicros());
    }

    private static List<String> order(PoolConfig.Fairness fairness) {
        Scheduler s = new Scheduler();
        PoolConfig c = Fixtures.fixed(1);
        c.fairness = fairness;
        c.acquireTimeoutMicros = 10 * SEC;
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), c, null);
        s.runUntil(100 * MS);
        Fixtures.Borrow held = Fixtures.borrow(s, p, "holder");
        List<String> served = new ArrayList<>();
        for (String id : new String[] {"a", "b", "c"}) {
            s.runUntil(s.now() + MS);
            p.acquire(id, "o", l -> {
                served.add(id);
                s.schedule(MS, l::close);
            }, f -> { });
        }
        held.lease.close();
        s.runUntil(s.now() + SEC);
        return served;
    }

    @Test
    void fifoServesTheOldestWaiterFirst() {
        assertEquals(List.of("a", "b", "c"), order(PoolConfig.Fairness.FIFO));
    }

    @Test
    void lifoServesTheNewestWaiterFirst() {
        assertEquals(List.of("c", "b", "a"), order(PoolConfig.Fairness.LIFO));
    }

    @Test
    void leakIsReportedOnceWithTheBorrowersOriginAndRequestId() {
        Scheduler s = new Scheduler();
        PoolConfig c = Fixtures.fixed(2);
        c.leakThresholdMicros = SEC;
        List<String> log = new ArrayList<>();
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), c, log);
        s.runUntil(100 * MS);
        Fixtures.Borrow b = Fixtures.borrow(s, p, "req-42", "Export.csv(Export.java:9)");
        s.runUntil(3 * SEC);
        assertEquals(1, p.leaks());
        assertEquals(1, log.size());
        assertTrue(log.get(0).contains("\"msg\":\"connection leak suspected\""), log.get(0));
        assertTrue(log.get(0).contains("\"requestId\":\"req-42\""), log.get(0));
        assertTrue(log.get(0).contains("\"origin\":\"Export.csv(Export.java:9)\""), log.get(0));
        b.lease.close();
        assertTrue(log.get(1).contains("previously reported leaked connection returned"), log.get(1));
        assertEquals(2, p.idle());
    }

    @Test
    void returningALeaseTwiceIsCountedAndIgnored() {
        Scheduler s = new Scheduler();
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), Fixtures.fixed(2), null);
        s.runUntil(100 * MS);
        Fixtures.Borrow b = Fixtures.borrow(s, p, "r");
        b.lease.close();
        b.lease.close();
        assertEquals(1, p.doubleReturns());
        assertEquals(2, p.idle());
        assertEquals(0, p.active());
    }

    @Test
    void maxLifetimeReplacesEveryConnection() {
        Scheduler s = new Scheduler();
        PoolConfig c = Fixtures.fixed(4);
        c.maxLifetimeMicros = 10 * SEC;
        c.jitter = 0;
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), c, null);
        s.runUntil(11 * SEC);
        assertEquals(8, p.created());
        assertEquals(4, p.closedBy().get("max lifetime"));
        assertEquals(4, p.total());
    }

    @Test
    void jitterSpreadsTheLifetimesApart() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        PoolConfig c = Fixtures.fixed(20);
        c.maxLifetimeMicros = 10 * SEC;
        c.jitter = 0.1; // each lives 9 s to 10 s
        ConnectionPool p = Fixtures.pool(db, c, null);
        s.runUntil(9 * SEC);
        long before = p.created();
        s.runUntil(9_500 * MS);
        long half = p.created() - before;
        s.runUntil(10_100 * MS);
        assertEquals(40, p.created());
        assertTrue(half > 2 && half < 18, "about half retire in the first half second, got " + half);
    }

    @Test
    void idleTimeoutShrinksTheBurstPoolBackToMinIdle() {
        Scheduler s = new Scheduler();
        PoolConfig c = Fixtures.fixed(10);
        c.minIdle = 2;
        c.idleTimeoutMicros = 5 * SEC;
        c.jitter = 0;
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), c, null);
        s.runUntil(100 * MS);
        assertEquals(2, p.total());
        List<Fixtures.Borrow> burst = Fixtures.borrowAll(s, p, 10);
        s.runUntil(SEC);
        assertEquals(10, p.total());
        burst.forEach(b -> b.lease.close());
        s.runUntil(20 * SEC);
        assertEquals(2, p.total());
        assertEquals(8, p.closedBy().get("idle timeout"));
    }

    @Test
    void validationOnBorrowReplacesAConnectionTheFirewallDropped() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s, d -> d.firewallIdleMicros = 2 * SEC);
        PoolConfig c = Fixtures.fixed(1);
        c.validation = PoolConfig.Validation.ON_BORROW;
        c.acquireTimeoutMicros = 2 * SEC;
        ConnectionPool p = Fixtures.pool(db, c, null);
        s.runUntil(5 * SEC);
        Fixtures.Borrow b = Fixtures.borrow(s, p, "r");
        s.runUntil(5_500 * MS);
        assertNotNull(b.lease, "a fresh connection replaced the dead one");
        assertEquals(1, p.validationFailures());
        assertEquals(2, p.created());
        QueryResult[] r = new QueryResult[1];
        db.execute(b.lease.conn(), Query.ping(), x -> r[0] = x);
        s.runUntil(5_600 * MS);
        assertTrue(r[0].ok());
    }

    @Test
    void keepaliveStopsTheFirewallFromDroppingIdleConnections() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s, d -> d.firewallIdleMicros = 2 * SEC);
        PoolConfig c = Fixtures.fixed(3);
        c.validation = PoolConfig.Validation.KEEPALIVE;
        c.keepaliveMicros = SEC;
        ConnectionPool p = Fixtures.pool(db, c, null);
        s.runUntil(60 * SEC);
        assertEquals(0, db.silentDrops());
        assertEquals(3, p.created());
        assertTrue(p.keepalives() >= 3 * 50, "pinged about once a second each: " + p.keepalives());
    }

    @Test
    void flushClosesIdleNowBorrowedOnReturnAndRefills() {
        Scheduler s = new Scheduler();
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), Fixtures.fixed(4), null);
        s.runUntil(100 * MS);
        Fixtures.Borrow b = Fixtures.borrow(s, p, "r");
        p.softEvictAll("test");
        assertEquals(1, p.active(), "the borrowed one stays until it comes back");
        assertEquals(0, p.idle(), "the idle ones closed at once");
        s.runUntil(200 * MS);
        b.lease.close();
        s.runUntil(300 * MS);
        assertEquals(4, p.total());
        assertEquals(4, p.closedBy().get("test"));
        assertEquals(8, p.created());
    }

    @Test
    void resizeShrinksAtOnceForIdleAndOnReturnForBorrowed() {
        Scheduler s = new Scheduler();
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), Fixtures.fixed(4), null);
        s.runUntil(100 * MS);
        List<Fixtures.Borrow> held = Fixtures.borrowAll(s, p, 3);
        p.resize(2);
        assertEquals(3, p.total());
        held.forEach(b -> b.lease.close());
        assertEquals(2, p.total());
        p.resize(6);
        s.runUntil(SEC);
        assertEquals(6, p.total());
    }

    @Test
    void sizingHelpersFollowTheFormulaAndLittlesLaw() {
        assertEquals(17, PoolConfig.formulaSize(8, 1));
        assertEquals(9.84, PoolConfig.littlesLaw(4_000, 2_460), 1e-9);
    }

    @Test
    void bugBackoffCountedEveryFailedOpenInsteadOfEveryRound() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        PoolConfig c = Fixtures.fixed(8);
        c.reconnect = new Backoff(50 * MS, 2 * SEC, true, false);
        ConnectionPool p = Fixtures.pool(db, c, null);
        s.runUntil(SEC);
        db.failover(60 * SEC);
        p.softEvictAll("failover"); // the first round: four opens, all refused after one round trip
        long attempts = p.connectAttempts();
        long roundAt = s.now();
        List<Long> gapsMs = new ArrayList<>();
        while (gapsMs.size() < 7) {
            assertTrue(s.runNext());
            if (p.connectAttempts() > attempts) {
                gapsMs.add((s.now() - roundAt) / MS);
                roundAt = s.now();
                attempts = p.connectAttempts();
            }
        }
        assertEquals(List.of(50L, 100L, 200L, 400L, 800L, 1_600L, 2_000L), gapsMs,
                "one doubling per round of attempts, not one per refused connection");
    }

    @Test
    void bugFailFastPoolBelowItsMaximumNeverGrew() {
        Scheduler s = new Scheduler();
        PoolConfig c = Fixtures.fixed(3);
        c.minIdle = 0;
        c.acquireTimeoutMicros = 0;
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), c, null);
        assertEquals(Failure.REJECTED, Fixtures.borrow(s, p, "first").failure);
        s.runUntil(100 * MS);
        assertNotNull(Fixtures.borrow(s, p, "second").lease, "the rejected call opened a connection for the next one");
        for (int i = 0; i < 20; i++) {
            Fixtures.borrow(s, p, "more-" + i);
        }
        s.runUntil(SEC);
        assertEquals(3, p.total(), "grows to the maximum and not past it");
    }

    private static ConnectionPool poolWithAKeepalivePingInFlight(Scheduler s, DatabaseServer db) {
        PoolConfig c = Fixtures.fixed(1);
        c.validation = PoolConfig.Validation.KEEPALIVE;
        c.keepaliveMicros = SEC;
        ConnectionPool p = Fixtures.pool(db, c, null);
        while (p.keepalives() == 0) {
            assertTrue(s.runNext());
        }
        assertEquals(1, p.active(), "the ping is on its way");
        return p;
    }

    @Test
    void bugConnectionBeingPingedSurvivedTheClose() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        ConnectionPool p = poolWithAKeepalivePingInFlight(s, db);
        p.close();
        s.runUntil(s.now() + 10 * SEC);
        assertEquals(0, p.total());
        assertEquals(0, db.connections(), "a closed pool leaves no session behind");
        assertEquals(1, p.keepalives(), "and pings nothing any more");
    }

    @Test
    void bugConnectionBeingPingedSurvivedTheFlush() {
        Scheduler s = new Scheduler();
        ConnectionPool p = poolWithAKeepalivePingInFlight(s, Fixtures.db(s));
        p.softEvictAll("failover");
        s.runUntil(s.now() + 100 * MS);
        assertEquals(1, p.closedBy().get("failover"));
        assertEquals(2, p.created(), "a fresh connection took its place");
        assertEquals(1, p.idle());
    }

    @Test
    void bugShrunkPoolKeptTheConnectionsThatWereStillOpening() {
        Scheduler s = new Scheduler();
        ConnectionPool p = Fixtures.pool(Fixtures.db(s), Fixtures.fixed(8), null);
        assertEquals(4, p.creating());
        p.resize(1);
        s.runUntil(SEC);
        assertEquals(1, p.total());
        assertEquals(3, p.closedBy().get("resized"));
    }

    @Test
    void bugBorrowerWaitingForAPingNeverHeardThatThePoolClosed() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s, d -> d.firewallIdleMicros = 2 * SEC);
        PoolConfig c = Fixtures.fixed(1);
        c.validation = PoolConfig.Validation.ON_BORROW;
        c.acquireTimeoutMicros = Long.MAX_VALUE;
        ConnectionPool p = Fixtures.pool(db, c, null);
        s.runUntil(5 * SEC);
        Fixtures.Borrow b = Fixtures.borrow(s, p, "r"); // the firewall dropped the connection: no pong comes
        p.close();
        s.runUntil(60 * SEC);
        assertEquals(Failure.CLOSED, b.failure);
        assertEquals(0, p.pending());
        assertEquals(0, p.total());
    }
}
