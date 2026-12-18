// Author: Animesh Kumar Dubey
package com.tutorials.pool.wire;

import com.tutorials.pool.core.Scheduler;
import java.util.function.Consumer;

/**
 * Something a pool keeps connections to: the simulated database, the external pooler in
 * front of it, or an HTTP service. Everything is asynchronous and runs on one
 * {@link Scheduler}, so the same code works on the virtual clock and in real time.
 *
 * @author Animesh Kumar Dubey
 */
public interface Backend {

    /** @return a short name for logs and metrics */
    String name();

    /** @return the clock every callback runs on */
    Scheduler scheduler();

    /**
     * Opens a connection: TCP handshake, TLS, authentication and session start. Exactly one
     * callback runs, later.
     *
     * @param ok     receives the open connection
     * @param failed receives the reason (refused, too many clients, server down)
     */
    void open(Consumer<Conn> ok, Consumer<String> failed);

    /**
     * Runs one statement (one transaction) on a connection. The callback runs once, later,
     * unless the connection was dropped silently, in which case it never runs and only the
     * caller's own timeout ends the wait (as with a real socket).
     *
     * @param c    an open connection of this backend
     * @param q    the statement
     * @param done receives the result
     */
    void execute(Conn c, Query q, Consumer<QueryResult> done);

    /**
     * Closes a connection (idempotent).
     *
     * @param c the connection
     */
    void close(Conn c);
}
