// Author: Animesh Kumar Dubey
package com.tutorials.pool.wire;

/**
 * The answer to one statement.
 *
 * @param status   how it ended
 * @param detail   error text, or null
 * @param value    rows read, a setting, or null
 * @param lsn      log sequence number: of the write on the primary, or the replica's applied
 *                 position for a read there
 * @param servedBy name of the server that answered
 * @author Animesh Kumar Dubey
 */
public record QueryResult(Status status, String detail, Object value, long lsn, String servedBy) {

    /** How a statement ended. */
    public enum Status {
        /** Done. */
        OK,
        /** The connection is dead (reset by a restarted or failed-over server). */
        BROKEN,
        /** The server ran it and returned an error (for example an unknown prepared statement). */
        ERROR
    }

    /**
     * @param value    result value
     * @param lsn      sequence number
     * @param servedBy server name
     * @return a successful result
     */
    public static QueryResult ok(Object value, long lsn, String servedBy) {
        return new QueryResult(Status.OK, null, value, lsn, servedBy);
    }

    /**
     * @param why      error text
     * @param servedBy server name
     * @return a broken-connection result
     */
    public static QueryResult broken(String why, String servedBy) {
        return new QueryResult(Status.BROKEN, why, null, 0, servedBy);
    }

    /**
     * @param why      error text
     * @param servedBy server name
     * @return a server error result
     */
    public static QueryResult error(String why, String servedBy) {
        return new QueryResult(Status.ERROR, why, null, 0, servedBy);
    }

    /** @return true for {@link Status#OK} */
    public boolean ok() {
        return status == Status.OK;
    }
}
