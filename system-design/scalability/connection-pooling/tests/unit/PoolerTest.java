// Author: Animesh Kumar Dubey
package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static unit.Fixtures.MS;
import static unit.Fixtures.SEC;

import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.pooler.ExternalPooler;
import com.tutorials.pool.wire.Conn;
import com.tutorials.pool.wire.Query;
import com.tutorials.pool.wire.QueryResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The external pooler (PgBouncer-style): many client connections on few server sessions,
 * and what transaction mode does to session state and prepared statements.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PoolerTest {

    private static ExternalPooler pooler(Scheduler s, DatabaseServer db, ExternalPooler.Mode mode, int sessions,
                                         boolean track) {
        ExternalPooler p = new ExternalPooler(db, "bouncer", mode, sessions, 1_000, 200, track, l -> { });
        s.runUntil(s.now() + SEC);
        return p;
    }

    private static List<Conn> clients(Scheduler s, ExternalPooler p, int n) {
        List<Conn> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            p.open(out::add, e -> { });
        }
        s.runUntil(s.now() + 10 * MS);
        return out;
    }

    private static QueryResult run(Scheduler s, ExternalPooler p, Conn c, Query q) {
        QueryResult[] r = new QueryResult[1];
        p.execute(c, q, x -> r[0] = x);
        s.runUntil(s.now() + 100 * MS);
        return r[0];
    }

    @Test
    void manyClientsShareFewServerSessions() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        ExternalPooler p = pooler(s, db, ExternalPooler.Mode.TRANSACTION, 4, false);
        List<Conn> cs = clients(s, p, 200);
        assertEquals(200, p.clients());
        assertEquals(4, db.connections());
        for (Conn c : cs) {
            assertTrue(run(s, p, c, Query.ping()).ok());
        }
    }

    @Test
    void transactionModeLeaksOneClientsSettingToAnother() {
        Scheduler s = new Scheduler();
        ExternalPooler p = pooler(s, Fixtures.db(s), ExternalPooler.Mode.TRANSACTION, 1, false);
        List<Conn> cs = clients(s, p, 2);
        run(s, p, cs.get(0), Query.set("timezone", "Asia/Kolkata"));
        assertEquals("Asia/Kolkata", run(s, p, cs.get(1), Query.show("timezone")).value(),
                "client B sees client A's SET: they share the one server session");
    }

    @Test
    void sessionModeKeepsSettingsApart() {
        Scheduler s = new Scheduler();
        ExternalPooler p = pooler(s, Fixtures.db(s), ExternalPooler.Mode.SESSION, 2, false);
        List<Conn> cs = clients(s, p, 2);
        run(s, p, cs.get(0), Query.set("timezone", "Asia/Kolkata"));
        assertEquals("default", run(s, p, cs.get(1), Query.show("timezone")).value());
        assertEquals("Asia/Kolkata", run(s, p, cs.get(0), Query.show("timezone")).value());
    }

    private static QueryResult executeOnTheOtherSession(boolean track, ExternalPooler[] out) {
        Scheduler s = new Scheduler();
        ExternalPooler p = pooler(s, Fixtures.db(s), ExternalPooler.Mode.TRANSACTION, 2, track);
        out[0] = p;
        List<Conn> cs = clients(s, p, 2);
        Conn a = cs.get(0);
        Conn b = cs.get(1);
        assertTrue(run(s, p, a, Query.prepare("get_order")).ok());
        p.execute(b, Query.work(1_000, 50_000), r -> { }); // B holds the session A prepared on
        QueryResult[] r = new QueryResult[1];
        p.execute(a, Query.execute("get_order"), x -> r[0] = x);
        s.runUntil(s.now() + 200 * MS);
        return r[0];
    }

    @Test
    void transactionModeLosesPreparedStatementsWithoutTracking() {
        QueryResult r = executeOnTheOtherSession(false, new ExternalPooler[1]);
        assertEquals(QueryResult.Status.ERROR, r.status());
        assertEquals("ERROR: prepared statement \"get_order\" does not exist", r.detail());
    }

    @Test
    void preparedStatementTrackingPreparesAgainOnTheNewSession() {
        ExternalPooler[] p = new ExternalPooler[1];
        QueryResult r = executeOnTheOtherSession(true, p);
        assertTrue(r.ok(), String.valueOf(r));
        assertEquals(1, p[0].rePrepares());
    }

    @Test
    void bugClientThatGaveUpOnADeadSessionTookItAwayForGood() {
        for (ExternalPooler.Mode mode : ExternalPooler.Mode.values()) {
            Scheduler s = new Scheduler();
            DatabaseServer db = Fixtures.db(s, d -> d.firewallIdleMicros = 5 * SEC);
            ExternalPooler p = pooler(s, db, mode, 1, false);
            s.runUntil(60 * SEC); // the firewall forgets the pooler's only session: no answer, no reset
            List<Conn> cs = clients(s, p, 2);
            assertNull(run(s, p, cs.get(0), Query.ping()));
            p.close(cs.get(0)); // the application's query timeout closes its connection
            QueryResult r = run(s, p, cs.get(1), Query.ping());
            assertNotNull(r, mode + ": the next client gets a fresh session");
            assertTrue(r.ok(), mode + ": " + r);
        }
    }

    @Test
    void bugSessionWasPinnedToAClientThatHadAlreadyLeft() {
        Scheduler s = new Scheduler();
        ExternalPooler p = pooler(s, Fixtures.db(s), ExternalPooler.Mode.SESSION, 1, false);
        List<Conn> cs = clients(s, p, 3);
        assertTrue(run(s, p, cs.get(0), Query.ping()).ok());
        assertNull(run(s, p, cs.get(1), Query.ping()), "waits: the only session is pinned to the first client");
        p.close(cs.get(1));
        p.close(cs.get(0));
        QueryResult r = run(s, p, cs.get(2), Query.ping());
        assertNotNull(r, "the session is free again");
        assertTrue(r.ok(), String.valueOf(r));
    }

    @Test
    void bugSessionModeHandedOneClientsSettingsToTheNext() {
        Scheduler s = new Scheduler();
        ExternalPooler p = pooler(s, Fixtures.db(s), ExternalPooler.Mode.SESSION, 1, false);
        List<Conn> cs = clients(s, p, 2);
        run(s, p, cs.get(0), Query.set("timezone", "Asia/Kolkata"));
        run(s, p, cs.get(0), Query.prepare("get_order"));
        p.close(cs.get(0));
        assertEquals("default", run(s, p, cs.get(1), Query.show("timezone")).value());
        assertEquals(QueryResult.Status.ERROR, run(s, p, cs.get(1), Query.execute("get_order")).status());
    }

    @Test
    void bugPoolerTriedEveryStaleSessionOnAClientAfterAFailover() {
        Scheduler s = new Scheduler();
        DatabaseServer db = Fixtures.db(s);
        ExternalPooler p = pooler(s, db, ExternalPooler.Mode.TRANSACTION, 4, false);
        List<Conn> cs = clients(s, p, 2);
        db.failover(0);
        assertEquals(QueryResult.Status.BROKEN, run(s, p, cs.get(0), Query.ping()).status());
        assertTrue(run(s, p, cs.get(1), Query.ping()).ok(), "the first reset flushed the other stale sessions");
        assertEquals(1, p.serverPool().flushes());
        assertEquals(4, db.connections());
    }
}
