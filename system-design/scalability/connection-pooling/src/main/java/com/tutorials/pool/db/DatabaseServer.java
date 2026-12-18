// Author: Animesh Kumar Dubey
package com.tutorials.pool.db;

import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.wire.Backend;
import com.tutorials.pool.wire.Conn;
import com.tutorials.pool.wire.Query;
import com.tutorials.pool.wire.QueryResult;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * A simulated database server with the four costs that make connection pooling matter.
 *
 * <ol>
 *   <li><b>A connection limit.</b> At most {@code maxConnections} sessions (open plus
 *       starting); more are refused with "too many clients already".</li>
 *   <li><b>Memory per session.</b> Every open session holds {@code memoryPerConnection}.</li>
 *   <li><b>Setup cost.</b> Opening a session takes a TCP round trip, TLS round trips, a
 *       backend start (CPU work shared with the queries, at most {@code startupSlots} at a
 *       time, the rest queue) and authentication round trips: 5.5 ms on an idle server with
 *       the defaults.</li>
 *   <li><b>Contention.</b> A query is CPU work then I/O wait. CPU work is shared by all
 *       queries in their CPU phase over {@code cores} cores (processor sharing), and every
 *       query in flight beyond the core count slows all CPU work by {@code contention}. So
 *       throughput rises with concurrency until the cores are busy, then falls: more
 *       connections running at once make the server do less.</li>
 * </ol>
 * It can also replicate to replicas with a lag, fail over (every session dies at once and
 * new ones are refused for a while) and model a firewall that silently drops idle
 * connections. Everything runs on the {@link Scheduler}; nothing here is thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class DatabaseServer implements Backend {

    private final Scheduler s;
    private final DbConfig cfg;

    // sessions
    private final Set<Conn> open = new LinkedHashSet<>();
    private final ArrayDeque<Startup> startupQueue = new ArrayDeque<>();
    private int starting;
    private int startupsRunning;
    private int generation;
    private long downUntil = -1;
    private long nextConnId;

    // query execution
    private final List<Exec> cpu = new ArrayList<>();
    private final Set<Exec> inFlight = new LinkedHashSet<>();
    private int active;
    private long psLast;
    private Scheduler.Timer psTimer;

    // data and replication
    private long lsn;
    private long appliedLsn;
    private final Map<String, List<String>> rows = new HashMap<>();
    private final List<DatabaseServer> replicas = new ArrayList<>();
    private DatabaseServer primary;
    private long replicaLagMicros;
    private long lastApplyAt;

    // counters
    private long accepted;
    private long refusedTooMany;
    private long refusedDown;
    private long queries;
    private long brokenQueries;
    private long silentDrops;
    private int peakConnections;
    private int peakStartupQueue;
    private int peakActive;
    private long busyMicros;

    private static final class Startup {
        final Consumer<Conn> ok;
        final Consumer<String> failed;
        final int generation;

        Startup(Consumer<Conn> ok, Consumer<String> failed, int generation) {
            this.ok = ok;
            this.failed = failed;
            this.generation = generation;
        }
    }

    private static final class Exec {
        final Conn conn;
        final Query q;
        final Consumer<QueryResult> done;
        final Runnable afterCpu;
        double remaining;
        Scheduler.Timer ioTimer;

        Exec(Conn conn, Query q, Consumer<QueryResult> done) {
            this.conn = conn;
            this.q = q;
            this.done = done;
            this.afterCpu = null;
        }

        Exec(double cpuMicros, Runnable afterCpu) {
            this.conn = null;
            this.q = null;
            this.done = null;
            this.afterCpu = afterCpu;
            this.remaining = cpuMicros;
        }
    }

    /**
     * @param scheduler the clock
     * @param config    settings (copied)
     */
    public DatabaseServer(Scheduler scheduler, DbConfig config) {
        this.s = scheduler;
        this.cfg = config.copy();
    }

    /**
     * Makes a replica of this server: every committed write is applied there after
     * {@code lagMicros}, in commit order.
     *
     * @param config    settings of the replica
     * @param lagMicros replication lag
     * @return the replica
     */
    public DatabaseServer addReplica(DbConfig config, long lagMicros) {
        DatabaseServer r = new DatabaseServer(s, config);
        r.primary = this;
        r.replicaLagMicros = lagMicros;
        replicas.add(r);
        return r;
    }

    @Override
    public String name() {
        return cfg.name;
    }

    @Override
    public Scheduler scheduler() {
        return s;
    }

    /** @return the settings */
    public DbConfig config() {
        return cfg;
    }

    // ------------------------------------------------------------------ sessions

    @Override
    public void open(Consumer<Conn> ok, Consumer<String> failed) {
        long rtt = cfg.rttMicros;
        if (down()) {
            refusedDown++;
            s.schedule(rtt, () -> failed.accept("connection refused: " + cfg.name + " is down"));
            return;
        }
        int gen = generation;
        // TCP handshake and TLS before the server sees the startup packet.
        s.schedule(rtt * (1 + cfg.tlsRoundTrips), () -> {
            if (down() || gen != generation) {
                refusedDown++;
                failed.accept("connection reset: " + cfg.name + " restarted");
                return;
            }
            if (open.size() + starting >= cfg.maxConnections) {
                refusedTooMany++;
                s.schedule(rtt / 2, () -> failed.accept("FATAL: sorry, too many clients already ("
                        + cfg.maxConnections + ")"));
                return;
            }
            starting++;
            startupQueue.add(new Startup(ok, failed, gen));
            peakStartupQueue = Math.max(peakStartupQueue, startupQueue.size());
            runStartups();
        });
    }

    private void runStartups() {
        while (startupsRunning < cfg.startupSlots && !startupQueue.isEmpty()) {
            Startup st = startupQueue.poll();
            startupsRunning++;
            // Starting a session is CPU work (fork, authentication, catalog cache), shared with
            // the queries: a reconnect storm slows every query down.
            psAdvance();
            cpu.add(new Exec(cfg.backendStartMicros, () -> startupDone(st)));
            psReschedule();
        }
    }

    private void startupDone(Startup st) {
        startupsRunning--;
        starting--;
        if (st.generation != generation) {
            st.failed.accept("connection reset: " + cfg.name + " restarted");
        } else {
            Conn c = new Conn(cfg.name + "#" + (++nextConnId), this, s.now());
            c.generation = generation;
            open.add(c);
            accepted++;
            peakConnections = Math.max(peakConnections, open.size());
            s.schedule(cfg.rttMicros * cfg.authRoundTrips, () -> {
                if (c.generation != generation) {
                    st.failed.accept("connection reset: " + cfg.name + " restarted");
                } else {
                    c.lastActivity = s.now();
                    st.ok.accept(c);
                }
            });
        }
        runStartups();
    }

    @Override
    public void close(Conn c) {
        if (c.closed) {
            return;
        }
        c.closed = true;
        open.remove(c);
    }

    private boolean down() {
        return downUntil >= 0 && s.now() < downUntil;
    }

    // ------------------------------------------------------------------ queries

    @Override
    public void execute(Conn c, Query q, Consumer<QueryResult> done) {
        long half = cfg.rttMicros / 2;
        if (c.closed) {
            s.schedule(0, () -> done.accept(QueryResult.broken("connection is closed", cfg.name)));
            return;
        }
        if (c.blackholed || (cfg.firewallIdleMicros > 0 && s.now() - c.lastActivity > cfg.firewallIdleMicros)) {
            // The firewall forgot this flow: packets vanish, no reset comes back.
            if (!c.blackholed) {
                silentDrops++;
                c.blackholed = true;
                open.remove(c);
            }
            return;
        }
        c.lastActivity = s.now();
        if (c.generation != generation || down()) {
            brokenQueries++;
            s.schedule(cfg.rttMicros, () -> done.accept(QueryResult.broken(
                    "connection reset: server closed the connection unexpectedly", cfg.name)));
            return;
        }
        if (q.op() == Query.Op.PING) {
            s.schedule(cfg.rttMicros, () -> done.accept(c.generation == generation
                    ? QueryResult.ok(1L, lsn, cfg.name) : QueryResult.broken("connection reset", cfg.name)));
            return;
        }
        Exec e = new Exec(c, q, done);
        s.schedule(half, () -> arrive(e));
    }

    private void arrive(Exec e) {
        if (e.conn.generation != generation || e.conn.closed) {
            brokenQueries++;
            s.schedule(cfg.rttMicros / 2, () -> e.done.accept(QueryResult.broken("connection reset", cfg.name)));
            return;
        }
        queries++;
        inFlight.add(e);
        psAdvance();
        active++;
        peakActive = Math.max(peakActive, active);
        e.remaining = e.q.cpuMicros();
        if (e.remaining > 0) {
            cpu.add(e);
            psReschedule();
        } else {
            psReschedule();
            startIo(e);
        }
    }

    private void startIo(Exec e) {
        e.ioTimer = s.schedule(e.q.ioMicros(), () -> finish(e));
    }

    private void finish(Exec e) {
        psAdvance();
        active--;
        inFlight.remove(e);
        psReschedule();
        QueryResult r = apply(e.conn, e.q);
        s.schedule(cfg.rttMicros / 2, () -> e.done.accept(r));
    }

    private QueryResult apply(Conn c, Query q) {
        switch (q.op()) {
            case WRITE -> {
                lsn++;
                appliedLsn = lsn;
                rows.computeIfAbsent(q.key(), k -> new ArrayList<>()).add(q.value());
                long at = lsn;
                for (DatabaseServer r : replicas) {
                    r.replicate(at, q.key(), q.value());
                }
                return QueryResult.ok(at, at, cfg.name);
            }
            case READ -> {
                List<String> v = q.key() == null ? List.of() : List.copyOf(rows.getOrDefault(q.key(), List.of()));
                return QueryResult.ok(v, appliedLsn, cfg.name);
            }
            case SET -> {
                c.settings.put(q.key(), q.value());
                return QueryResult.ok(q.value(), appliedLsn, cfg.name);
            }
            case SHOW -> {
                return QueryResult.ok(c.settings.getOrDefault(q.key(), "default"), appliedLsn, cfg.name);
            }
            case PREPARE -> {
                c.prepared.add(q.key());
                return QueryResult.ok(q.key(), appliedLsn, cfg.name);
            }
            case EXECUTE -> {
                if (!c.prepared.contains(q.key())) {
                    return QueryResult.error("ERROR: prepared statement \"" + q.key() + "\" does not exist", cfg.name);
                }
                return QueryResult.ok(q.key(), appliedLsn, cfg.name);
            }
            default -> {
                return QueryResult.ok(null, appliedLsn, cfg.name);
            }
        }
    }

    private void replicate(long at, String key, String value) {
        // Apply in commit order: never earlier than the previous apply.
        long when = Math.max(s.now() + replicaLagMicros, lastApplyAt);
        lastApplyAt = when;
        s.at(when, () -> {
            rows.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
            appliedLsn = at;
            lsn = at;
        });
    }

    // processor sharing with contention -------------------------------------------------

    private double rate() {
        int n = cpu.size();
        if (n == 0) {
            return 0;
        }
        double share = Math.min(1.0, (double) cfg.cores / n);
        return share / (1 + cfg.contention * Math.max(0, active - cfg.cores));
    }

    private void psAdvance() {
        long now = s.now();
        if (!cpu.isEmpty()) {
            double work = (now - psLast) * rate();
            for (Exec e : cpu) {
                e.remaining -= work;
            }
        }
        if (active > 0) {
            busyMicros += now - psLast;
        }
        psLast = now;
    }

    private void psReschedule() {
        if (psTimer != null) {
            psTimer.cancel();
            psTimer = null;
        }
        if (cpu.isEmpty()) {
            return;
        }
        double min = Double.MAX_VALUE;
        for (Exec e : cpu) {
            min = Math.min(min, e.remaining);
        }
        long delay = (long) Math.ceil(Math.max(0, min) / rate());
        psTimer = s.schedule(delay, this::psTick);
    }

    private void psTick() {
        psTimer = null;
        psAdvance();
        List<Exec> doneCpu = new ArrayList<>();
        for (Exec e : cpu) {
            if (e.remaining <= 0.5) {
                doneCpu.add(e);
            }
        }
        cpu.removeAll(doneCpu);
        psReschedule();
        for (Exec e : doneCpu) {
            if (e.afterCpu != null) {
                e.afterCpu.run();
            } else {
                startIo(e);
            }
        }
    }

    // ------------------------------------------------------------------ failures

    /**
     * Fails over: the server (or the primary behind the endpoint) dies and a standby takes
     * its place. Every session, every query in flight and every session being started is
     * lost; new connections are refused for {@code downMicros}. Committed data survives.
     *
     * @param downMicros how long new connections are refused
     */
    public void failover(long downMicros) {
        psAdvance();
        generation++;
        downUntil = s.now() + downMicros;
        open.clear(); // the clients do not know yet; their next use of a session gets a reset
        for (Exec e : new ArrayList<>(inFlight)) {
            if (e.ioTimer != null) {
                e.ioTimer.cancel();
            }
            brokenQueries++;
            s.schedule(cfg.rttMicros / 2, () -> e.done.accept(QueryResult.broken(
                    "connection reset: server closed the connection unexpectedly", cfg.name)));
        }
        inFlight.clear();
        List<Exec> startups = new ArrayList<>();
        for (Exec e : cpu) {
            if (e.afterCpu != null) {
                startups.add(e);
            }
        }
        cpu.clear();
        active = 0;
        psReschedule();
        List<Startup> queued = new ArrayList<>(startupQueue);
        startupQueue.clear();
        starting -= queued.size();
        for (Startup st : queued) {
            st.failed.accept("connection reset: " + cfg.name + " restarted");
        }
        for (Exec e : startups) {
            e.afterCpu.run(); // the generation changed, so the startup fails
        }
    }

    // ------------------------------------------------------------------ views

    /** @return open sessions */
    public int connections() {
        return open.size();
    }

    /** @return sessions being started or queued to start */
    public int starting() {
        return starting;
    }

    /** @return the most sessions open at once */
    public int peakConnections() {
        return peakConnections;
    }

    /** Starts measuring peaks (sessions, startup queue, active queries) again from now. */
    public void resetPeaks() {
        peakConnections = open.size();
        peakStartupQueue = startupQueue.size();
        peakActive = active;
    }

    /** @return the longest startup queue seen */
    public int peakStartupQueue() {
        return peakStartupQueue;
    }

    /** @return the most queries in flight at once */
    public int peakActive() {
        return peakActive;
    }

    /** @return queries in flight now */
    public int active() {
        return active;
    }

    /** @return memory held by open sessions, in bytes */
    public long memoryBytes() {
        return open.size() * cfg.memoryPerConnection;
    }

    /** @return sessions accepted since start */
    public long accepted() {
        return accepted;
    }

    /** @return connection attempts refused because the server was full */
    public long refusedTooMany() {
        return refusedTooMany;
    }

    /** @return connection attempts refused because the server was down */
    public long refusedDown() {
        return refusedDown;
    }

    /** @return queries run */
    public long queries() {
        return queries;
    }

    /** @return statements that hit a dead session */
    public long brokenQueries() {
        return brokenQueries;
    }

    /** @return connections the idle firewall dropped */
    public long silentDrops() {
        return silentDrops;
    }

    /** @return microseconds during which at least one query was in flight */
    public long busyMicros() {
        psAdvance();
        return busyMicros;
    }

    /** @return the last committed (primary) or applied (replica) log sequence number */
    public long appliedLsn() {
        return appliedLsn;
    }

    /** @return the primary of a replica, or null */
    public DatabaseServer primary() {
        return primary;
    }

    /** @return true while new connections are refused after a failover */
    public boolean isDown() {
        return down();
    }

    /**
     * @param key a row key
     * @return the rows of a key on this server
     */
    public List<String> rows(String key) {
        return List.copyOf(rows.getOrDefault(key, List.of()));
    }

    /** @return every key with its rows (for rebalancing) */
    public Map<String, List<String>> allRows() {
        return rows;
    }

    /**
     * Copies rows into this server outside the query path (a shard move's bulk copy).
     *
     * @param key   row key
     * @param value rows
     */
    public void load(String key, List<String> value) {
        rows.put(key, new ArrayList<>(value));
    }
}
