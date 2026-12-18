// Author: Animesh Kumar Dubey
package unit;

import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.db.DbConfig;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.Failure;
import com.tutorials.pool.pool.Lease;
import com.tutorials.pool.pool.PoolConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Small helpers shared by the unit tests: a database on a virtual clock, a pool on it, and
 * a borrow that records what happened.
 *
 * @author Animesh Kumar Dubey
 */
final class Fixtures {

    static final long MS = 1_000;
    static final long SEC = 1_000_000;

    private Fixtures() {
    }

    /** A database with the defaults (8 cores, max_connections 200, 5.5 ms to open a session). */
    static DatabaseServer db(Scheduler s) {
        return db(s, c -> { });
    }

    static DatabaseServer db(Scheduler s, Consumer<DbConfig> tweak) {
        DbConfig c = new DbConfig();
        tweak.accept(c);
        return new DatabaseServer(s, c);
    }

    static PoolConfig fixed(int size) {
        PoolConfig c = PoolConfig.fixed("test", size);
        c.seed = 7;
        return c;
    }

    static ConnectionPool pool(DatabaseServer db, PoolConfig c, List<String> log) {
        return new ConnectionPool(db, c, log == null ? l -> { } : log::add).start();
    }

    /** What one borrow got: a lease, a failure, or nothing yet. */
    static final class Borrow {
        Lease lease;
        Failure failure;
        long at = -1;
    }

    static Borrow borrow(Scheduler s, ConnectionPool p, String id) {
        return borrow(s, p, id, "Test.borrow(Test.java:1)");
    }

    static Borrow borrow(Scheduler s, ConnectionPool p, String id, String origin) {
        Borrow b = new Borrow();
        p.acquire(id, origin, l -> {
            b.lease = l;
            b.at = s.now();
        }, f -> {
            b.failure = f;
            b.at = s.now();
        });
        return b;
    }

    static List<Borrow> borrowAll(Scheduler s, ConnectionPool p, int n) {
        List<Borrow> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(borrow(s, p, "req-" + i));
        }
        return out;
    }
}
