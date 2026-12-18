// Author: Animesh Kumar Dubey
package com.tutorials.pool.wire;

/**
 * One statement. The cost is given in microseconds of CPU work and of I/O wait on the
 * server, measured on an idle server; contention stretches the CPU part.
 *
 * @param op         what it does
 * @param key        row key (user id) for reads and writes, setting or statement name otherwise
 * @param value      value written or set
 * @param cpuMicros  CPU work on the server
 * @param ioMicros   I/O wait on the server (disk, locks held by nobody else)
 * @author Animesh Kumar Dubey
 */
public record Query(Op op, String key, String value, long cpuMicros, long ioMicros) {

    /** Statement kinds. */
    public enum Op {
        /** Read the rows of a key. */
        READ,
        /** Append a row to a key; advances the log sequence number. */
        WRITE,
        /** {@code SELECT 1}: a liveness check, no work. */
        PING,
        /** {@code SET name = value} in the session. */
        SET,
        /** {@code SHOW name} from the session. */
        SHOW,
        /** {@code PREPARE name}. */
        PREPARE,
        /** {@code EXECUTE name}; fails if this session has not prepared it. */
        EXECUTE,
        /** A request to an HTTP service. */
        CALL
    }

    /** The default point query: 1 ms CPU and 1 ms I/O on an idle server. */
    public static final long CPU = 1_000;
    /** I/O part of the default query. */
    public static final long IO = 1_000;

    /**
     * @param key user id
     * @return a point read with the default cost
     */
    public static Query read(String key) {
        return new Query(Op.READ, key, null, CPU, IO);
    }

    /**
     * @param key   user id
     * @param value row to append
     * @return a single-row write with the default cost
     */
    public static Query write(String key, String value) {
        return new Query(Op.WRITE, key, value, CPU, IO);
    }

    /**
     * @param cpu CPU microseconds
     * @param io  I/O microseconds
     * @return an anonymous read of the given cost (a checkout query, a report)
     */
    public static Query work(long cpu, long io) {
        return new Query(Op.READ, null, null, cpu, io);
    }

    /** @return a liveness check */
    public static Query ping() {
        return new Query(Op.PING, null, null, 0, 0);
    }

    /**
     * @param name  setting
     * @param value value
     * @return {@code SET name = value}
     */
    public static Query set(String name, String value) {
        return new Query(Op.SET, name, value, 50, 0);
    }

    /**
     * @param name setting
     * @return {@code SHOW name}
     */
    public static Query show(String name) {
        return new Query(Op.SHOW, name, null, 50, 0);
    }

    /**
     * @param name statement name
     * @return {@code PREPARE name}
     */
    public static Query prepare(String name) {
        return new Query(Op.PREPARE, name, null, 200, 0);
    }

    /**
     * @param name statement name
     * @return {@code EXECUTE name} with the default query cost
     */
    public static Query execute(String name) {
        return new Query(Op.EXECUTE, name, null, CPU, IO);
    }

    /**
     * @param serverMicros time the HTTP service spends on the request
     * @return one HTTP request
     */
    public static Query call(long serverMicros) {
        return new Query(Op.CALL, null, null, 0, serverMicros);
    }
}
