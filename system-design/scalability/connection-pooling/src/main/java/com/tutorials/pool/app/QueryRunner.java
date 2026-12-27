// Author: Animesh Kumar Dubey
package com.tutorials.pool.app;

import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.Failure;
import com.tutorials.pool.pool.Lease;
import com.tutorials.pool.wire.Backend;
import com.tutorials.pool.wire.Conn;
import com.tutorials.pool.wire.Query;
import com.tutorials.pool.wire.QueryResult;
import java.util.function.Consumer;

/**
 * What application code does for one statement: get a connection, run the statement with
 * a timeout, give the connection back on every path, and decide what a connection-level
 * error means.
 *
 * <p>With a pool: borrow, run, return. On a broken connection (a reset after a failover)
 * it marks the lease broken, optionally flushes the whole pool (the other connections
 * point at the same dead server) and optionally retries once on a fresh connection, which
 * is safe for reads and for writes that are idempotent or did not commit. On a query
 * timeout the connection is closed (its state is unknown).
 *
 * <p>Without a pool ({@code pool == null}): open a connection for this request, run the
 * statement and close it, paying the setup cost every time.
 *
 * @author Animesh Kumar Dubey
 */
public final class QueryRunner {

    /** Settings of the application side. */
    public static final class Options {
        /** Retry once on a broken connection. */
        public boolean retryOnBroken = true;
        /** Flush the pool on the first broken connection. */
        public boolean flushOnBroken = true;
        /** Give up on a statement after this long (the socket or statement timeout). */
        public long queryTimeoutMicros = 2_000_000;
        /** Without a pool: give up on opening a connection after this long. */
        public long connectTimeoutMicros = 1_000_000;

        /** @return the naive options: no retry, no flush */
        public static Options naive() {
            Options o = new Options();
            o.retryOnBroken = false;
            o.flushOnBroken = false;
            return o;
        }
    }

    private final Scheduler s;
    private final Backend backend;
    private final ConnectionPool pool;
    private final Options opt;
    private long retries;

    /**
     * @param backend the server (used directly when there is no pool)
     * @param pool    the pool, or null to connect per request
     * @param options application settings
     */
    public QueryRunner(Backend backend, ConnectionPool pool, Options options) {
        this.s = backend.scheduler();
        this.backend = backend;
        this.pool = pool;
        this.opt = options;
    }

    /** @return the pool, or null */
    public ConnectionPool pool() {
        return pool;
    }

    /** @return retries after a broken connection */
    public long retries() {
        return retries;
    }

    /**
     * Runs one statement.
     *
     * @param requestId request id (for leak reports and logs)
     * @param origin    call site (for leak reports)
     * @param q         the statement
     * @param done      receives the outcome, once
     */
    public void run(String requestId, String origin, Query q, Consumer<Outcome> done) {
        long start = s.now();
        if (pool == null) {
            direct(start, q, done);
        } else {
            pooled(start, requestId, origin, q, 1, 0, done);
        }
    }

    private void pooled(long start, String requestId, String origin, Query q, int attempt, long waitedBefore,
                        Consumer<Outcome> done) {
        long asked = s.now();
        pool.acquire(requestId, origin, lease -> {
            long waited = waitedBefore + lease.waitedMicros();
            exec(lease.conn(), q, r -> {
                if (r == null) {
                    lease.markBroken(); // the session's state is unknown: do not reuse it
                    lease.close();
                    done.accept(new Outcome(Outcome.Status.QUERY_TIMEOUT, s.now() - start, waited, attempt, null,
                            "no answer within " + opt.queryTimeoutMicros / 1000 + " ms"));
                    return;
                }
                if (r.status() == QueryResult.Status.BROKEN) {
                    lease.markBroken();
                    lease.close();
                    if (opt.flushOnBroken) {
                        pool.softEvictAll("connection reset: failover suspected");
                    }
                    if (opt.retryOnBroken && attempt == 1) {
                        retries++;
                        pooled(start, requestId, origin, q, 2, waited, done);
                    } else {
                        done.accept(new Outcome(Outcome.Status.BROKEN, s.now() - start, waited, attempt, r,
                                r.detail()));
                    }
                    return;
                }
                lease.close();
                Outcome.Status st = r.ok() ? Outcome.Status.OK : Outcome.Status.QUERY_ERROR;
                done.accept(new Outcome(st, s.now() - start, waited, attempt, r, r.detail()));
            });
        }, failure -> done.accept(new Outcome(failure == Failure.TIMEOUT ? Outcome.Status.ACQUIRE_TIMEOUT
                : Outcome.Status.REJECTED, s.now() - start, waitedBefore + s.now() - asked, attempt, null,
                switch (failure) {
                    case TIMEOUT -> "connection is not available, request timed out after "
                            + pool.acquireTimeoutMicros() / 1000 + " ms";
                    case REJECTED -> "no idle connection (fail fast)";
                    case CLOSED -> "the pool is closed";
                })));
    }

    private void direct(long start, Query q, Consumer<Outcome> done) {
        boolean[] settled = new boolean[1];
        Scheduler.Timer t = s.schedule(opt.connectTimeoutMicros, () -> {
            if (!settled[0]) {
                settled[0] = true;
                done.accept(new Outcome(Outcome.Status.CONNECT_FAILED, s.now() - start, s.now() - start, 1, null,
                        "connect timeout"));
            }
        });
        backend.open(conn -> {
            if (settled[0]) {
                backend.close(conn);
                return;
            }
            settled[0] = true;
            t.cancel();
            long waited = s.now() - start;
            exec(conn, q, r -> {
                backend.close(conn);
                Outcome.Status st = r == null ? Outcome.Status.QUERY_TIMEOUT
                        : r.ok() ? Outcome.Status.OK
                        : r.status() == QueryResult.Status.BROKEN ? Outcome.Status.BROKEN : Outcome.Status.QUERY_ERROR;
                done.accept(new Outcome(st, s.now() - start, waited, 1, r, r == null ? "timeout" : r.detail()));
            });
        }, why -> {
            if (settled[0]) {
                return;
            }
            settled[0] = true;
            t.cancel();
            done.accept(new Outcome(Outcome.Status.CONNECT_FAILED, s.now() - start, s.now() - start, 1, null, why));
        });
    }

    /** Runs q with the query timeout; the callback gets null on timeout. */
    private void exec(Conn c, Query q, Consumer<QueryResult> cb) {
        boolean[] settled = new boolean[1];
        Scheduler.Timer t = s.schedule(opt.queryTimeoutMicros, () -> {
            if (!settled[0]) {
                settled[0] = true;
                cb.accept(null);
            }
        });
        c.backend().execute(c, q, r -> {
            if (settled[0]) {
                return;
            }
            settled[0] = true;
            t.cancel();
            cb.accept(r);
        });
    }
}
