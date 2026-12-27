// Author: Animesh Kumar Dubey
package com.tutorials.pool.wire;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * One open connection as both ends see it: a database session, a connection to the external
 * pooler, or a keep-alive HTTP connection.
 *
 * <p>The fields below the id belong to the {@link Backend} that opened the connection. The
 * database keeps the session state here ({@code SET} values and prepared statements live in
 * the server session, not in the client), which is exactly what breaks when a transaction
 * pooler hands the next transaction of a client to another server session.
 *
 * @author Animesh Kumar Dubey
 */
public final class Conn {

    private final String id;
    private final Backend backend;
    private final long openedAt;

    /** Server generation the session belongs to; a failover makes every older one stale. */
    public int generation;
    /** Last time a packet went over the connection (for idle firewalls and keepalive). */
    public long lastActivity;
    /** A middlebox dropped the connection silently: packets now vanish (no reset). */
    public boolean blackholed;
    /** Closed by either side. */
    public boolean closed;
    /** Session settings ({@code SET name = value}). */
    public final Map<String, String> settings = new HashMap<>();
    /** Prepared statement names of this session. */
    public final Set<String> prepared = new HashSet<>();
    /** Anything else the backend wants to keep per connection (the pooler: which server sessions the client uses). */
    public Object attachment;

    /**
     * @param id       unique id, for example {@code db-primary#12}
     * @param backend  the backend that opened it
     * @param openedAt open time in microseconds
     */
    public Conn(String id, Backend backend, long openedAt) {
        this.id = id;
        this.backend = backend;
        this.openedAt = openedAt;
        this.lastActivity = openedAt;
    }

    /** @return the connection id */
    public String id() {
        return id;
    }

    /** @return the backend that opened it */
    public Backend backend() {
        return backend;
    }

    /** @return open time in microseconds */
    public long openedAt() {
        return openedAt;
    }

    @Override
    public String toString() {
        return id;
    }
}
