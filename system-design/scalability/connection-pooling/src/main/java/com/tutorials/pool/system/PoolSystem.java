// Author: Animesh Kumar Dubey
package com.tutorials.pool.system;

import com.tutorials.pool.app.Outcome;
import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.db.DbConfig;
import com.tutorials.pool.metrics.Metrics;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.routing.ShardRouter;
import com.tutorials.pool.wire.Query;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The service behind the HTTP API: two shards, each a primary and a replica with its own
 * pool, routed by user id with read-your-writes; and a separate, small pool for reports on
 * shard 0's replica (the bulkhead), with leak detection on. Every method must be called
 * while holding this object's monitor; the {@link RealTimeDriver} runs the scheduler.
 *
 * @author Animesh Kumar Dubey
 */
public final class PoolSystem {

    /** Settings of the demo service. */
    public static final class Settings {
        /** Shards. */
        public int shards = 2;
        /** Connections per shard and role (checkout traffic). */
        public int poolSize = 8;
        /** Connections in the reports pool. */
        public int reportsPoolSize = 2;
        /** Checkout acquire timeout. */
        public long acquireTimeoutMicros = 500_000;
        /** Reports acquire timeout. */
        public long reportsAcquireTimeoutMicros = 100_000;
        /** Leak threshold of the reports pool. */
        public long leakThresholdMicros = 2_000_000;
        /** Replica lag. */
        public long replicaLagMicros = 20_000;
        /** Database max_connections. */
        public int maxConnections = 100;
        /** Report query I/O time. */
        public long reportIoMicros = 50_000;
    }

    private final Scheduler s = new Scheduler();
    private final Settings settings;
    private final Consumer<String> log;
    private final ShardRouter router;
    private final List<DatabaseServer> servers = new ArrayList<>();
    private final ConnectionPool reports;
    private final QueryRunner reportRunner;
    private final List<ConnectionPool> pools = new ArrayList<>();

    /**
     * @param settings settings
     * @param log      receives JSON log lines (pool warnings)
     */
    public PoolSystem(Settings settings, Consumer<String> log) {
        this.settings = settings;
        this.log = log;
        this.router = new ShardRouter(64, ShardRouter.ReadMode.READ_YOUR_WRITES);
        QueryRunner.Options opt = new QueryRunner.Options();
        for (int i = 0; i < settings.shards; i++) {
            DbConfig pc = new DbConfig();
            pc.name = "s" + i + "-primary";
            pc.maxConnections = settings.maxConnections;
            DatabaseServer primary = new DatabaseServer(s, pc);
            DbConfig rc = pc.copy();
            rc.name = "s" + i + "-replica";
            DatabaseServer replica = primary.addReplica(rc, settings.replicaLagMicros);
            servers.add(primary);
            servers.add(replica);
            PoolConfig cfg = PoolConfig.fixed("checkout", settings.poolSize);
            cfg.acquireTimeoutMicros = settings.acquireTimeoutMicros;
            cfg.seed = 18136 + i;
            ShardRouter.Shard sh = router.addShard(primary, replica, cfg, cfg, opt, log);
            pools.add(sh.primaryPool());
            pools.add(sh.replicaPool());
        }
        router.assignEvenly();
        PoolConfig rc = PoolConfig.fixed("reports", settings.reportsPoolSize);
        rc.acquireTimeoutMicros = settings.reportsAcquireTimeoutMicros;
        rc.leakThresholdMicros = settings.leakThresholdMicros;
        rc.seed = 18136 + 100;
        reports = new ConnectionPool(router.shards().get(0).replica(), rc, log).start();
        reportRunner = new QueryRunner(reports.backend(), reports, opt);
        pools.add(reports);
    }

    /** @return the clock */
    public Scheduler scheduler() {
        return s;
    }

    /** @return the router */
    public ShardRouter router() {
        return router;
    }

    /** @return every pool: per shard primary and replica, then reports */
    public List<ConnectionPool> pools() {
        return pools;
    }

    /** @return the reports pool */
    public ConnectionPool reportsPool() {
        return reports;
    }

    /** @return every database server, primaries and replicas */
    public List<DatabaseServer> servers() {
        return servers;
    }

    /**
     * Writes an order row for a user on the user's primary.
     *
     * @param user      user id
     * @param item      row value
     * @param requestId request id
     * @param done      the outcome (result value: the LSN)
     */
    public void placeOrder(String user, String item, String requestId, Consumer<Outcome> done) {
        router.write(user, item, requestId, "OrderController.place", done);
    }

    /**
     * Reads a user's orders.
     *
     * @param user      user id
     * @param mode      routing
     * @param requestId request id
     * @param done      the routed read
     */
    public void orders(String user, ShardRouter.ReadMode mode, String requestId, Consumer<ShardRouter.Read> done) {
        router.read(user, mode, requestId, "OrderController.list", done);
    }

    /**
     * Runs a report (5 ms CPU, {@code reportIoMicros} I/O) through the reports pool.
     *
     * @param requestId request id
     * @param done      outcome
     */
    public void report(String requestId, Consumer<Outcome> done) {
        reportRunner.run(requestId, "ReportController.daily", Query.work(5_000, settings.reportIoMicros), done);
    }

    /**
     * Borrows a reports connection and holds it, as a buggy handler that forgets to close it
     * would; returns it after {@code holdMicros} so the demo heals itself.
     *
     * @param requestId request id
     * @param origin    the borrowing call site (captured by the caller)
     * @param holdMicros how long to hold it
     * @param done      true if a connection was borrowed
     */
    public void leak(String requestId, String origin, long holdMicros, Consumer<Boolean> done) {
        reports.acquire(requestId, origin, lease -> {
            s.schedule(holdMicros, lease::close);
            done.accept(true);
        }, failure -> done.accept(false));
    }

    /**
     * Fails a shard's primary over: every open session goes stale; it refuses new ones for
     * {@code downMicros}.
     *
     * @param shard      shard number
     * @param downMicros downtime
     * @return the shard's primary name
     */
    public String failover(int shard, long downMicros) {
        if (shard < 0 || shard >= router.shards().size()) {
            throw new IllegalArgumentException("shard must be 0 to " + (router.shards().size() - 1));
        }
        DatabaseServer p = router.shards().get(shard).primary();
        p.failover(downMicros);
        return p.name();
    }

    /** @return a view of every pool */
    public List<Map<String, Object>> poolViews() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ConnectionPool p : pools) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("pool", p.name());
            v.put("server", p.backend().name());
            v.putAll(p.snapshot());
            out.add(v);
        }
        return out;
    }

    /**
     * Registers the pool and database metrics. Values are read at scrape time; the caller of
     * {@link Metrics#scrape()} must hold this object's monitor.
     *
     * @param m the registry
     */
    public void registerMetrics(Metrics m) {
        m.gauge("pool_connections", "connections in a pool by state (active = borrowed)", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (ConnectionPool p : pools) {
                out.add(sample(p, p.active(), "state", "active"));
                out.add(sample(p, p.idle(), "state", "idle"));
            }
            return out;
        });
        m.gauge("pool_max_connections", "configured maximum size of a pool",
                () -> each(p -> (double) p.maxSize()));
        m.gauge("pool_pending", "callers waiting for a connection", () -> each(p -> (double) p.pending()));
        m.computed("pool_acquire_timeouts_total", "counter", "acquires that gave up waiting",
                () -> each(p -> (double) p.timeouts()));
        m.computed("pool_connections_created_total", "counter", "connections opened by a pool",
                () -> each(p -> (double) p.created()));
        m.computed("pool_connect_failures_total", "counter", "failed connection attempts",
                () -> each(p -> (double) p.connectFailures()));
        m.computed("pool_leaks_suspected_total", "counter", "connections held longer than the leak threshold",
                () -> each(p -> (double) p.leaks()));
        m.computed("pool_connections_closed_total", "counter", "connections closed by a pool, by reason", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (ConnectionPool p : pools) {
                p.closedBy().forEach((reason, n) -> out.add(sample(p, n, "reason", reason)));
            }
            return out;
        });
        for (ConnectionPool p : pools) {
            m.attach("pool_acquire_wait_seconds", "time spent waiting for a connection", p.acquireWait(), "pool",
                    p.name(), "server", p.backend().name());
            m.attach("pool_usage_seconds", "time a connection was held per borrow", p.usage(), "pool", p.name(),
                    "server", p.backend().name());
        }
        m.gauge("db_connections", "sessions open on a database server",
                () -> servers.stream().map(d -> new Metrics.Sample(Map.of("server", d.name()),
                        d.connections())).toList());
        m.gauge("db_memory_bytes", "memory held by sessions on a database server",
                () -> servers.stream().map(d -> new Metrics.Sample(Map.of("server", d.name()),
                        d.memoryBytes())).toList());
        m.gauge("db_active_statements", "statements running on a database server",
                () -> servers.stream().map(d -> new Metrics.Sample(Map.of("server", d.name()),
                        d.active())).toList());
        m.computed("router_stale_reads_total", "counter", "replica reads older than the user's last write",
                () -> List.of(new Metrics.Sample(Map.of(), router.staleReads())));
        m.computed("router_primary_fallbacks_total", "counter", "read-your-writes reads sent to the primary",
                () -> List.of(new Metrics.Sample(Map.of(), router.primaryFallbacks())));
    }

    private List<Metrics.Sample> each(java.util.function.ToDoubleFunction<ConnectionPool> f) {
        List<Metrics.Sample> out = new ArrayList<>();
        for (ConnectionPool p : pools) {
            out.add(new Metrics.Sample(labels(p), f.applyAsDouble(p)));
        }
        return out;
    }

    private static Metrics.Sample sample(ConnectionPool p, double v, String k, String val) {
        Map<String, String> l = labels(p);
        l.put(k, val);
        return new Metrics.Sample(l, v);
    }

    private static Map<String, String> labels(ConnectionPool p) {
        Map<String, String> l = new LinkedHashMap<>();
        l.put("pool", p.name());
        l.put("server", p.backend().name());
        return l;
    }
}
