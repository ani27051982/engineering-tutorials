// Author: Animesh Kumar Dubey
package com.tutorials.pool.app;

import com.tutorials.pool.wire.QueryResult;

/**
 * How one request ended, as the application sees it.
 *
 * @param status       the outcome
 * @param totalMicros  from the request's start to the answer, including the wait for a
 *                     connection (or the time to open one, without a pool)
 * @param waitMicros   time spent getting a connection (sum over attempts)
 * @param attempts     1, or 2 when a broken connection was retried
 * @param result       the database answer when there was one
 * @param detail       error text when there was one
 * @author Animesh Kumar Dubey
 */
public record Outcome(Status status, long totalMicros, long waitMicros, int attempts, QueryResult result,
                      String detail) {

    /** Request outcomes. */
    public enum Status {
        /** Answered. */
        OK,
        /** No pooled connection within the acquire timeout. */
        ACQUIRE_TIMEOUT,
        /** Fail-fast pool had nothing idle, or the pool is closed. */
        REJECTED,
        /** Without a pool: the server refused or did not finish the new connection. */
        CONNECT_FAILED,
        /** The connection was dead (failover) and there was no retry left. */
        BROKEN,
        /** No answer within the query timeout (a silently dropped connection). */
        QUERY_TIMEOUT,
        /** The server returned an error. */
        QUERY_ERROR
    }

    /** @return true when answered */
    public boolean ok() {
        return status == Status.OK;
    }
}
