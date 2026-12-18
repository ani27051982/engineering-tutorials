// Author: Animesh Kumar Dubey
package com.tutorials.pool.pool;

import com.tutorials.pool.wire.Conn;

/**
 * A borrowed connection. Give it back with {@link #close()} exactly once, on every path
 * (in real Java code: try-with-resources). A lease that is never closed is a leak: the pool
 * shrinks by one for good, and the leak detector reports where it was borrowed.
 *
 * @author Animesh Kumar Dubey
 */
public final class Lease implements AutoCloseable {

    final ConnectionPool pool;
    final ConnectionPool.Pooled pooled;
    final String requestId;
    final String origin;
    final long acquiredAt;
    final long waitedMicros;
    boolean closed;
    boolean broken;
    boolean reportedLeak;
    com.tutorials.pool.core.Scheduler.Timer leakTimer;

    Lease(ConnectionPool pool, ConnectionPool.Pooled pooled, String requestId, String origin, long acquiredAt,
          long waitedMicros) {
        this.pool = pool;
        this.pooled = pooled;
        this.requestId = requestId;
        this.origin = origin;
        this.acquiredAt = acquiredAt;
        this.waitedMicros = waitedMicros;
    }

    /** @return the connection */
    public Conn conn() {
        return pooled.conn;
    }

    /** @return how long the borrower waited for it, in microseconds */
    public long waitedMicros() {
        return waitedMicros;
    }

    /** @return the pool it came from */
    public ConnectionPool pool() {
        return pool;
    }

    /** @return where it was borrowed (for the leak report) */
    public String origin() {
        return origin;
    }

    /**
     * Marks the connection as dead (a connection-level error such as a reset): the pool
     * closes it on return instead of handing it to the next borrower.
     */
    public void markBroken() {
        broken = true;
    }

    /** Returns the connection to the pool. A second call does nothing. */
    @Override
    public void close() {
        pool.release(this);
    }
}
