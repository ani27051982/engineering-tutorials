// Author: Animesh Kumar Dubey
package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static unit.Fixtures.MS;
import static unit.Fixtures.SEC;

import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.db.DbConfig;
import com.tutorials.pool.wire.Conn;
import com.tutorials.pool.wire.Query;
import com.tutorials.pool.wire.QueryResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The simulated database: session limit and memory, processor sharing with contention,
 * failover, silent firewall drops and replica lag.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DatabaseTest {

    private static List<Conn> open(Scheduler s, DatabaseServer db, int n, List<String> errors) {
        List<Conn> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            db.open(out::add, errors::add);
        }
        s.runUntil(s.now() + SEC);
        return out;
    }

    @Test
    void refusesSessionsPastMaxConnectionsAndChargesMemoryPerSession() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s, c -> c.maxConnections = 5);
        List<String> errors = new ArrayList<>();
        List<Conn> conns = open(s, db, 7, errors);
        assertEquals(5, conns.size());
        assertEquals(List.of("FATAL: sorry, too many clients already (5)", "FATAL: sorry, too many clients already (5)"),
                errors);
        assertEquals(5L * 10 * 1024 * 1024, db.memoryBytes());
        db.close(conns.get(0));
        assertEquals(4, db.connections());
    }

    @Test
    void sessionStartsQueueBehindFourSlots() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        List<Long> at = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            db.open(c -> at.add(s.now()), e -> { });
        }
        s.runUntil(SEC);
        assertEquals(8, at.size());
        assertTrue(at.get(7) >= at.get(0) + 3 * MS, "the fifth start waits for a slot: " + at);
    }

    private static long throughput(int concurrent) {
        Scheduler s = new Scheduler();
        DbConfig cfg = new DbConfig();
        cfg.maxConnections = 1_000;
        DatabaseServer db = new DatabaseServer(s, cfg);
        List<Conn> conns = open(s, db, concurrent, new ArrayList<>());
        long start = s.now();
        long[] done = new long[1];
        for (Conn c : conns) {
            loop(s, db, c, done, start + SEC);
        }
        s.runUntil(start + SEC);
        return done[0];
    }

    private static void loop(Scheduler s, DatabaseServer db, Conn c, long[] done, long until) {
        if (s.now() >= until) {
            return;
        }
        db.execute(c, Query.work(1_000, 1_000), r -> {
            done[0]++;
            loop(s, db, c, done, until);
        });
    }

    @Test
    void throughputPeaksNearTheCoresAndFallsWithContention() {
        long at8 = throughput(8);
        long at16 = throughput(16);
        long at128 = throughput(128);
        assertTrue(at16 > at8, "16 busy sessions keep 8 cores fed while half wait on I/O: " + at8 + " " + at16);
        assertTrue(at128 < at16 / 2, "128 busy sessions thrash: " + at16 + " " + at128);
    }

    @Test
    void failoverBreaksOpenSessionsAndRefusesNewOnesWhileDown() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        Conn c = open(s, db, 1, new ArrayList<>()).get(0);
        db.failover(500 * MS);
        QueryResult[] r = new QueryResult[1];
        db.execute(c, Query.ping(), x -> r[0] = x);
        List<String> errors = new ArrayList<>();
        db.open(x -> { }, errors::add);
        s.runUntil(s.now() + 100 * MS);
        assertEquals(QueryResult.Status.BROKEN, r[0].status());
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).contains("down"), errors.get(0));
        s.runUntil(s.now() + SEC);
        assertEquals(1, open(s, db, 1, new ArrayList<>()).size(), "accepts sessions again after the downtime");
    }

    @Test
    void firewallDropsIdleSessionsSilently() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s, c -> c.firewallIdleMicros = SEC);
        Conn c = open(s, db, 1, new ArrayList<>()).get(0);
        s.runUntil(s.now() + 2 * SEC);
        QueryResult[] r = new QueryResult[1];
        db.execute(c, Query.ping(), x -> r[0] = x);
        s.runUntil(s.now() + 60 * SEC);
        assertNull(r[0], "no answer: the packets go nowhere");
        assertEquals(1, db.silentDrops());
    }

    @Test
    void replicaAppliesWritesAfterTheLag() {
        Scheduler s = new Scheduler();
        DatabaseServer primary = Fixtures.db(s);
        DbConfig rc = new DbConfig();
        rc.name = "replica";
        DatabaseServer replica = primary.addReplica(rc, 30 * MS);
        Conn c = open(s, primary, 1, new ArrayList<>()).get(0);
        long[] lsn = new long[1];
        primary.execute(c, Query.write("u-1", "book"), r -> lsn[0] = r.lsn());
        s.runUntil(s.now() + 10 * MS);
        assertEquals(1, lsn[0]);
        assertEquals(0, replica.appliedLsn());
        assertEquals(List.of(), replica.rows("u-1"));
        s.runUntil(s.now() + 30 * MS);
        assertEquals(1, replica.appliedLsn());
        assertEquals(List.of("book"), replica.rows("u-1"));
    }
}
