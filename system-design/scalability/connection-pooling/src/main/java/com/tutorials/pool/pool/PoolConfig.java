// Author: Animesh Kumar Dubey
package com.tutorials.pool.pool;

import com.tutorials.pool.core.Backoff;

/**
 * Settings of one {@link ConnectionPool}. The names follow HikariCP where an equivalent
 * exists ({@code maximumPoolSize}, {@code minimumIdle}, {@code connectionTimeout},
 * {@code maxLifetime}, {@code idleTimeout}, {@code keepaliveTime},
 * {@code leakDetectionThreshold}); the defaults here are scaled for the simulation.
 *
 * @author Animesh Kumar Dubey
 */
public final class PoolConfig {

    /** Order in which waiting borrowers get a connection that frees up. */
    public enum Fairness {
        /** Oldest waiter first: fair, but under overload every waiter waits almost the full timeout. */
        FIFO,
        /** Newest waiter first: unfair, but under overload the ones served are served fast. */
        LIFO
    }

    /** How the pool makes sure a connection is alive before handing it out. */
    public enum Validation {
        /** Trust it. */
        NONE,
        /** Ping it at borrow time if it has been idle longer than {@code validationBypassMicros}. */
        ON_BORROW,
        /** Ping idle connections every {@code keepaliveMicros} in the background. */
        KEEPALIVE
    }

    /** Pool name in logs and metrics. */
    public String name = "pool";
    /** Most connections, idle plus in use plus being opened. */
    public int maxSize = 10;
    /** Connections kept open even when idle; -1 means equal to {@code maxSize} (a fixed-size pool). */
    public int minIdle = -1;
    /** Longest a borrower waits; 0 fails at once when nothing is idle; {@link Long#MAX_VALUE} waits forever. */
    public long acquireTimeoutMicros = 250_000;
    /** Who gets a freed connection. */
    public Fairness fairness = Fairness.FIFO;
    /** Longest the pool waits for a new connection to open before giving up on it. */
    public long connectTimeoutMicros = 1_000_000;
    /** Connections opened at the same time, at most. */
    public int maxConcurrentCreates = 4;
    /** Delay between failed opens. */
    public Backoff reconnect = Backoff.standard();
    /** Retire a connection after this long (0: never). */
    public long maxLifetimeMicros;
    /** Close an idle connection above {@code minIdle} after this long (0: never). */
    public long idleTimeoutMicros;
    /**
     * Random reduction of each connection's lifetime and idle timeout, as a fraction (0.025
     * removes up to 2.5%), so connections opened together do not all retire together.
     */
    public double jitter = 0.025;
    /** Liveness checking. */
    public Validation validation = Validation.NONE;
    /** With {@code ON_BORROW}: no ping if the connection was used this recently. */
    public long validationBypassMicros = 500_000;
    /** Longest a ping may take before the connection counts as dead. */
    public long validationTimeoutMicros = 250_000;
    /** With {@code KEEPALIVE}: ping interval for idle connections. */
    public long keepaliveMicros = 30_000_000;
    /** Warn when a borrower holds a connection longer than this (0: off). */
    public long leakThresholdMicros;
    /** How often the housekeeper retires idle connections and refills to {@code minIdle}. */
    public long housekeepingMicros = 1_000_000;
    /** Seed for the jitter. */
    public long seed = 1;

    /** @return a copy */
    public PoolConfig copy() {
        PoolConfig c = new PoolConfig();
        c.name = name;
        c.maxSize = maxSize;
        c.minIdle = minIdle;
        c.acquireTimeoutMicros = acquireTimeoutMicros;
        c.fairness = fairness;
        c.connectTimeoutMicros = connectTimeoutMicros;
        c.maxConcurrentCreates = maxConcurrentCreates;
        c.reconnect = reconnect;
        c.maxLifetimeMicros = maxLifetimeMicros;
        c.idleTimeoutMicros = idleTimeoutMicros;
        c.jitter = jitter;
        c.validation = validation;
        c.validationBypassMicros = validationBypassMicros;
        c.validationTimeoutMicros = validationTimeoutMicros;
        c.keepaliveMicros = keepaliveMicros;
        c.leakThresholdMicros = leakThresholdMicros;
        c.housekeepingMicros = housekeepingMicros;
        c.seed = seed;
        return c;
    }

    /**
     * @param name    pool name
     * @param maxSize maximum (and, by default, minimum) size
     * @return a fixed-size pool configuration
     */
    public static PoolConfig fixed(String name, int maxSize) {
        PoolConfig c = new PoolConfig();
        c.name = name;
        c.maxSize = maxSize;
        return c;
    }

    /** @return the effective minimum idle count */
    public int effectiveMinIdle() {
        return minIdle < 0 ? maxSize : Math.min(minIdle, maxSize);
    }

    /**
     * The starting point from the HikariCP wiki "About Pool Sizing" (credited there to the
     * PostgreSQL project): connections = cores * 2 + effective spindles.
     *
     * @param cores    database CPU cores
     * @param spindles effective spindles (1 for an SSD, 0 when the data set is cached)
     * @return the suggested pool size for the whole database
     */
    public static int formulaSize(int cores, int spindles) {
        return cores * 2 + spindles;
    }

    /**
     * Little's law: connections busy on average = throughput * time each request holds one.
     *
     * @param requestsPerSecond throughput the pool must carry
     * @param holdMicros        time a request holds a connection
     * @return busy connections on average (round up and add headroom for bursts)
     */
    public static double littlesLaw(double requestsPerSecond, long holdMicros) {
        return requestsPerSecond * holdMicros / 1e6;
    }
}
