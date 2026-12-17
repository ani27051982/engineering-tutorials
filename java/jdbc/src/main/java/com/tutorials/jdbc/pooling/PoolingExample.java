package com.tutorials.jdbc.pooling;

import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.PrintStream;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Lesson 9: connection pooling with HikariCP.
 *
 * <p><b>Why pool.</b> Opening a physical connection means a TCP handshake, often TLS, then
 * authentication and session setup on the server: milliseconds to tens of milliseconds, and real
 * memory on the server for each one. A web application that opened a connection per request would
 * spend most of its time connecting and could exhaust the server's connection limit. A pool keeps
 * a few connections open and lends them out: {@code getConnection()} borrows one,
 * {@code close()} gives it back (the physical connection stays open). The pool is a
 * {@link javax.sql.DataSource}, so the code from lesson 1 does not change.
 *
 * <p><b>Settings that matter</b> (see {@link #config}):
 * <ul>
 *   <li>{@code maximumPoolSize}: the most connections the pool will open. Bigger is not faster:
 *       a database runs only as many queries at once as it has cores and disks, and extra
 *       connections just queue inside it. Start small (HikariCP's guide suggests about
 *       {@code cores * 2 + effective spindles}) and measure.</li>
 *   <li>{@code minimumIdle}: HikariCP recommends leaving it equal to the maximum (a fixed-size
 *       pool), which avoids opening connections under load spikes.</li>
 *   <li>{@code connectionTimeout}: how long {@code getConnection()} waits for a free connection
 *       before throwing {@link SQLTransientConnectionException} (default 30 s, minimum 250 ms).
 *       A short timeout turns an exhausted pool into a fast, visible error.</li>
 *   <li>{@code leakDetectionThreshold}: logs a warning, with the stack trace of the code that
 *       borrowed it, when a connection has been out longer than this (minimum 2000 ms, 0 = off).
 *       A connection someone forgot to close is the classic way to run a pool dry.</li>
 *   <li>{@code maxLifetime} (default 30 min) should be a little shorter than any timeout the
 *       database or a firewall applies to idle connections.</li>
 *   <li>Driver properties via {@code addDataSourceProperty}, for example the MySQL statement cache
 *       ({@link Databases#poolProperties()}).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class PoolingExample {

    private PoolingExample() {
    }

    /**
     * A HikariCP configuration for {@code db}.
     *
     * @param db the database
     * @param poolSize the fixed pool size (maximumPoolSize = minimumIdle)
     * @param connectionTimeoutMs how long a borrower waits, at least 250
     * @param leakThresholdMs leak warning threshold, 0 (off) or at least 2000
     * @return the configuration
     */
    public static HikariConfig config(Databases db, int poolSize, long connectionTimeoutMs, long leakThresholdMs) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("books-pool-" + db.key());
        // A JDBC URL is enough: HikariCP finds the driver through DriverManager. (The alternative,
        // setDataSourceClassName, makes it instantiate the vendor's DataSource instead.)
        config.setJdbcUrl(db.url());
        config.setUsername(db.user());
        config.setPassword(db.password());
        config.setMaximumPoolSize(poolSize);
        config.setMinimumIdle(poolSize);
        config.setConnectionTimeout(connectionTimeoutMs);
        config.setLeakDetectionThreshold(leakThresholdMs);
        db.poolProperties().forEach(config::addDataSourceProperty);
        return config;
    }

    /**
     * Runs {@code tasks} short queries on {@code threads} threads through {@code pool}, each
     * holding its connection for {@code holdMs}, and returns the distinct database session ids
     * that served them. With a pool of N, there are never more than N.
     *
     * @param pool the pool
     * @param db the database, for its session-id query
     * @param tasks number of borrow/query/return cycles
     * @param threads concurrent borrowers
     * @param holdMs how long each borrower keeps the connection
     * @return the session ids seen
     * @throws Exception if a task fails
     */
    public static Set<String> sessionsUsed(HikariDataSource pool, Databases db, int tasks, int threads, long holdMs) throws Exception {
        Set<String> sessions = ConcurrentHashMap.newKeySet();
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                futures.add(executor.submit(() -> {
                    try (Connection conn = pool.getConnection();
                         Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(db.sessionIdQuery())) {
                        rs.next();
                        sessions.add(rs.getString(1));
                        Thread.sleep(holdMs); // pretend to do some work while holding it
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            executor.shutdown();
        }
        return sessions;
    }

    /**
     * Borrows every connection of the pool, then asks for one more: that request waits
     * {@code connectionTimeout} and fails.
     *
     * @param pool the pool
     * @param size its maximum size
     * @return the exception the extra request got
     * @throws SQLException if borrowing the first {@code size} connections fails
     */
    public static SQLException exhaust(HikariDataSource pool, int size) throws SQLException {
        List<Connection> held = new ArrayList<>();
        try {
            for (int i = 0; i < size; i++) {
                held.add(pool.getConnection());
            }
            try (Connection extra = pool.getConnection()) {
                throw new IllegalStateException("pool handed out more than " + size + " connections: " + extra);
            } catch (SQLException expected) {
                return expected;
            }
        } finally {
            for (Connection c : held) {
                c.close(); // back to the pool
            }
        }
    }

    /**
     * Prints the walkthrough on the database chosen by {@link Databases#current()}.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        demo(out, Databases.current());
    }

    /**
     * Prints the walkthrough on one database. Takes a little over two seconds, because it
     * holds a connection past the leak-detection threshold on purpose.
     *
     * @param out where to print
     * @param db the database to use
     */
    public static void demo(PrintStream out, Databases db) {
        out.println("== Lesson 9: connection pooling with HikariCP (" + db.key() + ") ==");
        try {
            db.ensureNamespace();
            try (Connection conn = db.connect()) {
                Books.reset(conn, db);
            }
            out.println("data source properties for " + db.key() + ": "
                    + (db.poolProperties().isEmpty() ? "(none needed)" : new java.util.TreeMap<>(db.poolProperties())));
            int size = 3;
            try (HikariDataSource pool = new HikariDataSource(config(db, size, 500, 2000))) {
                out.println("pool: maximumPoolSize=" + pool.getMaximumPoolSize() + ", minimumIdle=" + pool.getMinimumIdle()
                        + ", connectionTimeout=" + pool.getConnectionTimeout() + " ms, leakDetectionThreshold="
                        + pool.getLeakDetectionThreshold() + " ms");

                Set<String> sessions = sessionsUsed(pool, db, 24, 8, 20);
                out.println("24 queries on 8 threads -> distinct database sessions <= pool size " + size + ": "
                        + (sessions.size() <= size) + " (each physical connection reused)");
                out.println("connections the pool keeps open: " + pool.getHikariPoolMXBean().getTotalConnections()
                        + ", in use now: " + pool.getHikariPoolMXBean().getActiveConnections());

                SQLException timeout = exhaust(pool, size);
                out.println("all " + size + " borrowed, one more request -> " + timeout.getClass().getSimpleName()
                        + " after " + pool.getConnectionTimeout() + " ms");

                // A "leak": a connection kept longer than leakDetectionThreshold. HikariCP logs a
                // WARN with the borrower's stack trace to stderr (slf4j-simple); it does not
                // reclaim the connection, because it cannot know the borrower is finished.
                try (Connection slow = pool.getConnection()) {
                    Thread.sleep(2300);
                    out.println("held one connection 2.3 s > 2 s threshold -> leak warning logged (see stderr), connection still valid: "
                            + slow.isValid(2));
                }
            }
            out.println("pool closed: every physical connection closed");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the demo on the console; pass {@code -Ddb=postgresql} (or set {@code DB}) to use a
     * real database.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
