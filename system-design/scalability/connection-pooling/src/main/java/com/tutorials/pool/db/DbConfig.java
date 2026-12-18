// Author: Animesh Kumar Dubey
package com.tutorials.pool.db;

/**
 * Settings of the simulated database server. The defaults describe one PostgreSQL-like
 * primary with 8 cores and SSD storage, reached over a same-zone network.
 *
 * @author Animesh Kumar Dubey
 */
public final class DbConfig {

    /** Server name in logs and metrics. */
    public String name = "db";
    /** CPU cores: queries in their CPU phase share them. */
    public int cores = 8;
    /** Effective spindles, only used by the sizing formula (SSD: 1). */
    public int spindles = 1;
    /** Most sessions (open plus starting) the server accepts, like {@code max_connections}. */
    public int maxConnections = 200;
    /** Server memory per open session, in bytes (work memory, caches, process). */
    public long memoryPerConnection = 10L * 1024 * 1024;
    /** Network round trip between client and server. */
    public long rttMicros = 500;
    /** Round trips for TLS (1.2: 2, 1.3: 1). */
    public int tlsRoundTrips = 2;
    /** Round trips for authentication (password exchange). */
    public int authRoundTrips = 2;
    /** Server time to start a session (fork a backend, load catalogs). */
    public long backendStartMicros = 3_000;
    /** Sessions the server can start at the same time; more queue (FIFO). */
    public int startupSlots = 4;
    /**
     * Contention coefficient: every query running beyond the core count makes all CPU work
     * this much slower (locks, context switches, cache misses), as in the universal
     * scalability law.
     */
    public double contention = 0.03;
    /** A middlebox drops connections idle longer than this, silently (0: never). */
    public long firewallIdleMicros;

    /** @return a copy of these settings */
    public DbConfig copy() {
        DbConfig c = new DbConfig();
        c.name = name;
        c.cores = cores;
        c.spindles = spindles;
        c.maxConnections = maxConnections;
        c.memoryPerConnection = memoryPerConnection;
        c.rttMicros = rttMicros;
        c.tlsRoundTrips = tlsRoundTrips;
        c.authRoundTrips = authRoundTrips;
        c.backendStartMicros = backendStartMicros;
        c.startupSlots = startupSlots;
        c.contention = contention;
        c.firewallIdleMicros = firewallIdleMicros;
        return c;
    }

    /**
     * @return client-side cost of opening one session on an idle server: TCP, TLS and
     *         authentication round trips plus the backend start
     */
    public long setupMicros() {
        return rttMicros * (1 + tlsRoundTrips + authRoundTrips) + backendStartMicros;
    }
}
