// Author: Animesh Kumar Dubey
package com.tutorials.pool.pool;

import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.http.Json;
import com.tutorials.pool.metrics.LatencyHistogram;
import com.tutorials.pool.wire.Backend;
import com.tutorials.pool.wire.Conn;
import com.tutorials.pool.wire.Query;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * A connection pool built from scratch, with the ideas of HikariCP and no library.
 *
 * <p><b>Borrow.</b> {@link #acquire} hands out the most recently used idle connection
 * (so the rest stay idle and can be retired). If none is idle the borrower waits in a queue
 * (FIFO or LIFO) for at most {@code acquireTimeoutMicros}, and the pool opens new
 * connections up to {@code maxSize}, a few at a time. A pool with a timeout of 0 fails at
 * once instead of queueing. A connection that frees up goes straight to a waiter.
 *
 * <p><b>Return.</b> {@link Lease#close()} puts the connection back, unless it is marked
 * broken, marked for eviction, past its lifetime or above the size, in which case it is
 * closed and replaced if needed.
 *
 * <p><b>Lifecycle.</b> Each connection retires after {@code maxLifetimeMicros} minus a random
 * jitter (so connections opened together do not all reconnect together); idle connections
 * above {@code minIdle} close after the (jittered) {@code idleTimeoutMicros}; liveness is
 * checked on borrow or by a background keepalive; a borrower holding a connection longer
 * than {@code leakThresholdMicros} is logged with the place it borrowed from; failed opens
 * are retried with back-off; {@link #softEvictAll} flushes every connection after a
 * failover.
 *
 * <p>Not thread-safe: one call at a time. The simulation has one thread; in the HTTP service
 * the real-time driver and the request handlers take turns under one lock.
 *
 * @author Animesh Kumar Dubey
 */
public final class ConnectionPool {

    /** A pooled connection and its bookkeeping. */
    static final class Pooled {
        final Conn conn;
        final long createdAt;
        long lastUsed;
        long idleTimeout;
        boolean inUse;
        boolean evict;
        String evictReason;
        Scheduler.Timer lifetimeTimer;
        Scheduler.Timer keepaliveTimer;

        Pooled(Conn conn, long createdAt) {
            this.conn = conn;
            this.createdAt = createdAt;
            this.lastUsed = createdAt;
        }
    }

    private static final class Waiter {
        final String requestId;
        final String origin;
        final Consumer<Lease> ok;
        final Consumer<Failure> failed;
        final long since;
        Scheduler.Timer timeout;
        boolean done;

        Waiter(String requestId, String origin, Consumer<Lease> ok, Consumer<Failure> failed, long since) {
            this.requestId = requestId;
            this.origin = origin;
            this.ok = ok;
            this.failed = failed;
            this.since = since;
        }
    }

    private final Scheduler s;
    private final Backend backend;
    private final PoolConfig cfg;
    private final Consumer<String> log;
    private final SplittableRandom rnd;

    private final LinkedHashSet<Pooled> all = new LinkedHashSet<>();
    private final ArrayDeque<Pooled> idle = new ArrayDeque<>();
    private final ArrayDeque<Waiter> waiters = new ArrayDeque<>();
    private int creating;
    private int consecutiveFailures;
    private int retryRound;
    private Scheduler.Timer retryTimer;
    private Scheduler.Timer housekeeper;
    private boolean closed;
    private String lastConnectError;

    private long requests;
    private long acquired;
    private long waitedAcquires;
    private long timeouts;
    private long rejected;
    private long created;
    private long connectAttempts;
    private long connectFailures;
    private long wastedConnects;
    private long leaks;
    private long validations;
    private long validationFailures;
    private long keepalives;
    private long flushes;
    private long doubleReturns;
    private int peakPending;
    private final Map<String, Long> closedBy = new TreeMap<>();
    private final LatencyHistogram acquireWait = new LatencyHistogram();
    private final LatencyHistogram usage = new LatencyHistogram();

    /**
     * Creates the pool; call {@link #start()} to open the minimum idle connections.
     *
     * @param backend where connections go
     * @param config  settings (copied)
     * @param log     receives JSON log lines (leaks, connect failures, flushes)
     */
    public ConnectionPool(Backend backend, PoolConfig config, Consumer<String> log) {
        this.s = backend.scheduler();
        this.backend = backend;
        this.cfg = config.copy();
        this.log = log;
        this.rnd = new SplittableRandom(cfg.seed);
    }

    /**
     * Opens the minimum idle connections in the background and starts the housekeeper.
     *
     * @return this pool
     */
    public ConnectionPool start() {
        maybeCreate();
        if (cfg.housekeepingMicros > 0) {
            housekeeper = s.schedule(cfg.housekeepingMicros, this::housekeep);
        }
        return this;
    }

    // ------------------------------------------------------------------ borrow

    /**
     * Borrows a connection. Exactly one callback runs: now if a connection is idle (or the
     * pool fails fast), otherwise later.
     *
     * @param requestId the request id, for the leak report
     * @param origin    where the borrow happens (a short stack), for the leak report
     * @param ok        receives the lease
     * @param failed    receives the reason when no connection came in time
     */
    public void acquire(String requestId, String origin, Consumer<Lease> ok, Consumer<Failure> failed) {
        requests++;
        Waiter w = new Waiter(requestId, origin, ok, failed, s.now());
        if (closed) {
            w.done = true;
            failed.accept(Failure.CLOSED);
            return;
        }
        if (cfg.acquireTimeoutMicros == 0) {
            dropDeadIdle();
            if (idle.isEmpty()) {
                w.done = true;
                rejected++;
                maybeCreate();
                growAfterReject();
                failed.accept(Failure.REJECTED);
                return;
            }
        } else if (cfg.acquireTimeoutMicros != Long.MAX_VALUE) {
            w.timeout = s.schedule(cfg.acquireTimeoutMicros, () -> timeOut(w));
        }
        waiters.addLast(w);
        dispatch();
        if (!w.done) {
            peakPending = Math.max(peakPending, waiters.size());
            maybeCreate();
        }
    }

    /**
     * A rejected caller does not queue, so {@link #maybeCreate} sees no waiter for it. Without
     * this a fail-fast pool that holds less than its maximum would reject for ever.
     */
    private void growAfterReject() {
        if (!closed && retryTimer == null && creating < cfg.maxConcurrentCreates
                && all.size() + creating < cfg.maxSize) {
            create();
        }
    }

    private void dropDeadIdle() {
        while (!idle.isEmpty() && idle.peekFirst().evict) {
            Pooled p = idle.pollFirst();
            closeConn(p, p.evictReason);
        }
    }

    /** Hands idle connections to waiters until one side runs out. */
    private void dispatch() {
        while (!waiters.isEmpty() && !idle.isEmpty()) {
            Pooled p = idle.pollFirst();
            if (p.evict) {
                closeConn(p, p.evictReason);
                continue;
            }
            Waiter w = cfg.fairness == PoolConfig.Fairness.FIFO ? waiters.pollFirst() : waiters.pollLast();
            serve(w, p);
        }
        if (!waiters.isEmpty()) {
            maybeCreate();
        }
    }

    private void serve(Waiter w, Pooled p) {
        boolean check = cfg.validation == PoolConfig.Validation.ON_BORROW
                && s.now() - p.lastUsed > cfg.validationBypassMicros;
        if (!check) {
            handOut(w, p);
            return;
        }
        p.inUse = true;
        ping(p, alive -> {
            p.inUse = false;
            if (closed) {
                closeConn(p, "pool closed");
                failClosed(w);
            } else if (alive) {
                handOut(w, p);
            } else {
                closeConn(p, "validation failed");
                requeue(w);
                maybeCreate();
                dispatch();
            }
        });
    }

    private void requeue(Waiter w) {
        if (w.done) {
            return;
        }
        if (cfg.acquireTimeoutMicros == 0) {
            w.done = true;
            rejected++;
            w.failed.accept(Failure.REJECTED);
            return;
        }
        if (cfg.fairness == PoolConfig.Fairness.FIFO) {
            waiters.addFirst(w);
        } else {
            waiters.addLast(w);
        }
    }

    private void handOut(Waiter w, Pooled p) {
        if (w.done || !all.contains(p)) {
            if (all.contains(p) && !closeIfUnwanted(p)) {
                offer(p);
            }
            return;
        }
        w.done = true;
        if (w.timeout != null) {
            w.timeout.cancel();
        }
        p.inUse = true;
        long waited = s.now() - w.since;
        acquired++;
        if (waited > 0) {
            waitedAcquires++;
        }
        acquireWait.record(waited);
        Lease lease = new Lease(this, p, w.requestId, w.origin, s.now(), waited);
        if (cfg.leakThresholdMicros > 0) {
            lease.leakTimer = s.schedule(cfg.leakThresholdMicros, () -> reportLeak(lease));
        }
        w.ok.accept(lease);
    }

    private void timeOut(Waiter w) {
        if (w.done) {
            return;
        }
        w.done = true;
        waiters.remove(w);
        timeouts++;
        w.failed.accept(Failure.TIMEOUT);
    }

    // ------------------------------------------------------------------ return

    void release(Lease lease) {
        if (lease.closed) {
            doubleReturns++;
            return;
        }
        lease.closed = true;
        if (lease.leakTimer != null) {
            lease.leakTimer.cancel();
        }
        if (lease.reportedLeak) {
            log("INFO", "previously reported leaked connection returned", lease, null);
        }
        Pooled p = lease.pooled;
        usage.record(s.now() - lease.acquiredAt);
        p.lastUsed = s.now();
        p.inUse = false;
        if (!all.contains(p)) {
            return;
        }
        if (lease.broken) {
            closeConn(p, "broken");
            maybeCreate();
        } else if (!closeIfUnwanted(p)) {
            offer(p);
        }
    }

    /**
     * Every connection that is about to go idle passes here, whoever had it: a borrower, a
     * ping, or the creator. While it was out of the idle queue the pool may have been closed,
     * flushed or shrunk, or its lifetime may have ended.
     *
     * @return true if the pool did not want it back and closed it
     */
    private boolean closeIfUnwanted(Pooled p) {
        if (closed) {
            closeConn(p, "pool closed");
        } else if (p.evict) {
            closeConn(p, p.evictReason);
            maybeCreate();
        } else if (all.size() > cfg.maxSize) {
            closeConn(p, "resized");
        } else {
            return false;
        }
        return true;
    }

    private void offer(Pooled p) {
        p.inUse = false;
        idle.addFirst(p);
        dispatch();
    }

    // ------------------------------------------------------------------ open

    private void maybeCreate() {
        if (closed || retryTimer != null) {
            return;
        }
        int minIdle = cfg.effectiveMinIdle();
        while (creating < cfg.maxConcurrentCreates && all.size() + creating < cfg.maxSize
                && (waiters.size() > creating || all.size() + creating < minIdle)) {
            create();
        }
    }

    private void create() {
        creating++;
        connectAttempts++;
        boolean[] settled = new boolean[1];
        Scheduler.Timer t = s.schedule(cfg.connectTimeoutMicros, () -> {
            if (settled[0]) {
                return;
            }
            settled[0] = true;
            creating--;
            createFailed("connect timeout after " + cfg.connectTimeoutMicros / 1000 + " ms");
        });
        backend.open(conn -> {
            if (settled[0]) {
                wastedConnects++; // opened after we gave up: the server did the work for nothing
                backend.close(conn);
                return;
            }
            settled[0] = true;
            t.cancel();
            creating--;
            created(conn);
        }, why -> {
            if (settled[0]) {
                return;
            }
            settled[0] = true;
            t.cancel();
            creating--;
            createFailed(why);
        });
    }

    private void created(Conn conn) {
        if (consecutiveFailures > 0) {
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("afterFailures", consecutiveFailures);
            log("INFO", "connected again", null, extra);
        }
        consecutiveFailures = 0;
        retryRound = 0;
        created++;
        Pooled p = new Pooled(conn, s.now());
        all.add(p);
        if (closeIfUnwanted(p)) {
            return;
        }
        if (cfg.maxLifetimeMicros > 0) {
            long life = cfg.maxLifetimeMicros - (long) (cfg.maxLifetimeMicros * cfg.jitter * rnd.nextDouble());
            p.lifetimeTimer = s.schedule(life, () -> retire(p));
        }
        if (cfg.idleTimeoutMicros > 0) {
            p.idleTimeout = cfg.idleTimeoutMicros - (long) (cfg.idleTimeoutMicros * cfg.jitter * rnd.nextDouble());
        }
        if (cfg.validation == PoolConfig.Validation.KEEPALIVE) {
            scheduleKeepalive(p);
        }
        offer(p);
        maybeCreate();
    }

    private void createFailed(String why) {
        connectFailures++;
        consecutiveFailures++;
        lastConnectError = why;
        if (consecutiveFailures == 1) {
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("error", why);
            log("WARN", "cannot open connection", null, extra);
        }
        if (retryTimer == null && !closed) {
            // Several opens run at a time and fail together. They are one round: counting each of
            // them would jump from the first delay to the cap in two rounds.
            long delay = cfg.reconnect.delay(++retryRound, rnd);
            retryTimer = s.schedule(delay, () -> {
                retryTimer = null;
                maybeCreate();
            });
        }
    }

    // ------------------------------------------------------------------ lifecycle

    private void retire(Pooled p) {
        if (!all.contains(p)) {
            return;
        }
        if (p.inUse) {
            p.evict = true;
            p.evictReason = "max lifetime";
            return;
        }
        closeConn(p, "max lifetime");
        maybeCreate();
    }

    private void housekeep() {
        housekeeper = null;
        if (closed) {
            return;
        }
        if (cfg.idleTimeoutMicros > 0) {
            List<Pooled> oldestFirst = new ArrayList<>(idle);
            java.util.Collections.reverse(oldestFirst);
            for (Pooled p : oldestFirst) {
                if (all.size() <= cfg.effectiveMinIdle()) {
                    break;
                }
                if (s.now() - p.lastUsed >= p.idleTimeout) {
                    closeConn(p, "idle timeout");
                }
            }
        }
        maybeCreate();
        housekeeper = s.schedule(cfg.housekeepingMicros, this::housekeep);
    }

    private void scheduleKeepalive(Pooled p) {
        long every = cfg.keepaliveMicros - (long) (cfg.keepaliveMicros * 0.1 * rnd.nextDouble());
        p.keepaliveTimer = s.schedule(every, () -> {
            if (!all.contains(p)) {
                return;
            }
            if (p.inUse || !idle.contains(p)) {
                scheduleKeepalive(p);
                return;
            }
            idle.remove(p);
            p.inUse = true;
            keepalives++;
            ping(p, alive -> {
                p.inUse = false;
                if (!all.contains(p)) {
                    return;
                }
                if (!alive) {
                    closeConn(p, "keepalive failed");
                    maybeCreate();
                } else if (!closeIfUnwanted(p)) {
                    idle.addLast(p);
                    scheduleKeepalive(p);
                    dispatch();
                }
            });
        });
    }

    private void ping(Pooled p, Consumer<Boolean> alive) {
        validations++;
        boolean[] settled = new boolean[1];
        Scheduler.Timer t = s.schedule(cfg.validationTimeoutMicros, () -> {
            if (!settled[0]) {
                settled[0] = true;
                validationFailures++;
                alive.accept(false);
            }
        });
        backend.execute(p.conn, Query.ping(), r -> {
            if (settled[0]) {
                return;
            }
            settled[0] = true;
            t.cancel();
            if (!r.ok()) {
                validationFailures++;
            }
            alive.accept(r.ok());
        });
    }

    private void reportLeak(Lease lease) {
        if (lease.closed) {
            return;
        }
        lease.reportedLeak = true;
        leaks++;
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("heldMs", (s.now() - lease.acquiredAt) / 1000.0);
        log("WARN", "connection leak suspected", lease, extra);
    }

    private void closeConn(Pooled p, String reason) {
        if (!all.remove(p)) {
            return;
        }
        idle.remove(p);
        if (p.lifetimeTimer != null) {
            p.lifetimeTimer.cancel();
        }
        if (p.keepaliveTimer != null) {
            p.keepaliveTimer.cancel();
        }
        backend.close(p.conn);
        closedBy.merge(reason, 1L, Long::sum);
    }

    /**
     * Flushes the pool: closes every idle connection now and every borrowed one when it comes
     * back, then opens fresh ones. Call it on a connection-level error that means the server
     * behind the pool changed (a failover), so the other connections are not tried one by
     * one by user requests.
     *
     * @param reason why, for the log and the close counters
     */
    public void softEvictAll(String reason) {
        flushes++;
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("reason", reason);
        extra.put("connections", all.size());
        log("WARN", "pool flushed", null, extra);
        for (Pooled p : new ArrayList<>(all)) {
            p.evict = true;
            p.evictReason = reason;
            if (!p.inUse) {
                closeConn(p, reason);
            }
        }
        maybeCreate();
    }

    /**
     * Changes the maximum size (and the minimum of a fixed-size pool). Extra idle connections
     * close now, extra borrowed ones when they come back.
     *
     * @param maxSize new maximum
     */
    public void resize(int maxSize) {
        if (maxSize < 1) {
            throw new IllegalArgumentException("maxSize must be >= 1");
        }
        cfg.maxSize = maxSize;
        while (all.size() > maxSize && !idle.isEmpty()) {
            closeConn(idle.peekLast(), "resized");
        }
        maybeCreate();
        dispatch();
    }

    /** Closes the pool: waiters fail, idle connections close, borrowed ones close on return. */
    public void close() {
        closed = true;
        if (housekeeper != null) {
            housekeeper.cancel();
        }
        for (Waiter w : new ArrayList<>(waiters)) {
            failClosed(w);
        }
        waiters.clear();
        for (Pooled p : new ArrayList<>(idle)) {
            closeConn(p, "pool closed");
        }
    }

    private void failClosed(Waiter w) {
        if (w.done) {
            return;
        }
        w.done = true;
        if (w.timeout != null) {
            w.timeout.cancel();
        }
        w.failed.accept(Failure.CLOSED);
    }

    private void log(String level, String msg, Lease lease, Map<String, Object> extra) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("t", String.format(Locale.ROOT, "%.3f", s.now() / 1e6));
        line.put("level", level);
        line.put("msg", msg);
        line.put("pool", cfg.name);
        if (lease != null) {
            line.put("conn", lease.pooled.conn.id());
            line.put("requestId", lease.requestId);
            line.put("origin", lease.origin);
        }
        if (extra != null) {
            line.putAll(extra);
        }
        log.accept(Json.write(line));
    }

    // ------------------------------------------------------------------ views

    /** @return the pool name */
    public String name() {
        return cfg.name;
    }

    /** @return the backend */
    public Backend backend() {
        return backend;
    }

    /** @return the current maximum size */
    public int maxSize() {
        return cfg.maxSize;
    }

    /** @return the acquire timeout in microseconds */
    public long acquireTimeoutMicros() {
        return cfg.acquireTimeoutMicros;
    }

    /** @return connections lent out (or being validated) */
    public int active() {
        int n = 0;
        for (Pooled p : all) {
            if (p.inUse) {
                n++;
            }
        }
        return n;
    }

    /** @return idle connections */
    public int idle() {
        return idle.size();
    }

    /** @return borrowers waiting */
    public int pending() {
        return waiters.size();
    }

    /** @return open connections (idle plus active) */
    public int total() {
        return all.size();
    }

    /** @return connections being opened */
    public int creating() {
        return creating;
    }

    /** @return acquire calls */
    public long requests() {
        return requests;
    }

    /** @return successful borrows */
    public long acquired() {
        return acquired;
    }

    /** @return borrows that had to wait */
    public long waitedAcquires() {
        return waitedAcquires;
    }

    /** @return borrows that timed out */
    public long timeouts() {
        return timeouts;
    }

    /** @return fail-fast rejections */
    public long rejected() {
        return rejected;
    }

    /** @return connections opened */
    public long created() {
        return created;
    }

    /** @return attempts to open a connection */
    public long connectAttempts() {
        return connectAttempts;
    }

    /** @return failed attempts to open a connection */
    public long connectFailures() {
        return connectFailures;
    }

    /** @return connections that opened after the pool gave up on them */
    public long wastedConnects() {
        return wastedConnects;
    }

    /** @return suspected leaks reported */
    public long leaks() {
        return leaks;
    }

    /** @return liveness pings sent (borrow validation and keepalive) */
    public long validations() {
        return validations;
    }

    /** @return pings that failed or timed out */
    public long validationFailures() {
        return validationFailures;
    }

    /** @return keepalive rounds */
    public long keepalives() {
        return keepalives;
    }

    /** @return flushes */
    public long flushes() {
        return flushes;
    }

    /** @return second returns of the same lease (ignored) */
    public long doubleReturns() {
        return doubleReturns;
    }

    /** @return the longest waiter queue seen */
    public int peakPending() {
        return peakPending;
    }

    /** @return the last connect error, or null */
    public String lastConnectError() {
        return lastConnectError;
    }

    /** @return connections closed, by reason */
    public Map<String, Long> closedBy() {
        return new TreeMap<>(closedBy);
    }

    /** @return the acquire-wait histogram */
    public LatencyHistogram acquireWait() {
        return acquireWait;
    }

    /** @return the histogram of how long borrowers held a connection */
    public LatencyHistogram usage() {
        return usage;
    }

    /** @return a JSON-friendly snapshot for {@code GET /pools} */
    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", cfg.name);
        m.put("backend", backend.name());
        m.put("maxSize", cfg.maxSize);
        m.put("active", active());
        m.put("idle", idle());
        m.put("pending", pending());
        m.put("creating", creating);
        m.put("created", created);
        m.put("acquired", acquired);
        m.put("timeouts", timeouts);
        m.put("rejected", rejected);
        m.put("connectFailures", connectFailures);
        m.put("leaksSuspected", leaks);
        m.put("doubleReturns", doubleReturns);
        m.put("closed", closedBy());
        m.put("acquireWaitP99Ms", acquireWait.percentileMicros(0.99) / 1000.0);
        return m;
    }
}
