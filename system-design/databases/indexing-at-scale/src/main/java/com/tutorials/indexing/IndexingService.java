package com.tutorials.indexing;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.metrics.Metrics;
import com.tutorials.indexing.planner.CostModel;
import com.tutorials.indexing.planner.Executor;
import com.tutorials.indexing.planner.Planner;
import com.tutorials.indexing.planner.Query;
import com.tutorials.indexing.planner.Statistics;
import com.tutorials.indexing.shard.ShardedOrders;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import com.tutorials.indexing.table.IndexBuild;
import com.tutorials.indexing.table.IndexDef;
import com.tutorials.indexing.table.Row;
import com.tutorials.indexing.table.RowGenerator;
import com.tutorials.indexing.table.Schema;
import com.tutorials.indexing.table.Table;
import com.tutorials.indexing.http.Json;
import com.tutorials.indexing.support.TimeSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The service behind the HTTP API: one {@code orders} table on a simulated disk with a buffer
 * pool, its indexes, the cost-based planner, and a 16-shard copy of the orders with a local and a
 * global index on {@code userId} (the global one in two flavours: synchronous and asynchronous).
 *
 * <p>Every table operation holds one lock (a single-writer engine, like SQLite, keeps the example
 * small); an online index build gives the lock back after every batch, so inserts keep flowing
 * while it runs, and a blocking build holds it for the whole build. Statistics are re-collected
 * automatically when more than 10% of the rows changed since the last ANALYZE.
 *
 * @author Animesh Kumar Dubey
 */
public final class IndexingService {

    /**
     * Settings.
     *
     * @param rows             rows loaded at start
     * @param users            distinct users in the generated rows
     * @param poolPages        buffer pool size in pages
     * @param buildBatchRows   rows per online-build batch
     * @param buildPauseMillis pause between batches (0 with {@code background} off)
     * @param shardedRows      orders loaded into the sharded cluster
     * @param background       run online builds and the async index applier on background threads
     * @param seed             random seed
     */
    public record Config(int rows, int users, int poolPages, int buildBatchRows, long buildPauseMillis,
                         int shardedRows, boolean background, long seed) {

        /** @return 50,000 rows, a 2,000-page pool (4 KiB pages), background work on */
        public static Config defaults() {
            return new Config(50_000, 5_000, 2_000, 2_000, 2, 20_000, true, 42);
        }

        /** @return a small, fully synchronous setup for tests */
        public static Config forTests() {
            return new Config(5_000, 500, 200, 500, 0, 2_000, false, 42);
        }
    }

    /** Statement outcome with the pages it touched. */
    private record Io(long pagesRead, long pagesFromDisk) {
    }

    private final Object lock = new Object();
    private final Config config;
    private final TimeSource clock;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final BufferPool pool;
    private final Table orders;
    private final RowGenerator generator;
    private final ShardedOrders syncCluster;
    private final ShardedOrders asyncCluster;
    private Statistics stats;
    private long changesSinceAnalyze;
    private long analyzeRuns;
    private long asyncIndexLagMaxMicros;
    private ScheduledExecutorService background;
    /** Set by {@link #stop}: running online builds end after their current batch. */
    private volatile boolean stopped;

    /**
     * Creates the table, its indexes and the sharded cluster, and runs ANALYZE.
     *
     * @param config  settings
     * @param clock   time source for the sharded cluster's async index
     * @param metrics registry for counters and gauges
     * @param log     receives structured JSON event lines
     */
    public IndexingService(Config config, TimeSource clock, Metrics metrics, Consumer<String> log) {
        this.config = config;
        this.clock = clock;
        this.metrics = metrics;
        this.log = log;
        this.pool = new BufferPool(new PageStore(4096), config.poolPages());
        this.orders = new Table("orders", pool);
        this.generator = new RowGenerator(config.seed(), config.users());
        for (int i = 0; i < config.rows(); i++) {
            orders.insert(generator.next(orders.nextId()));
        }
        orders.createIndex(IndexDef.on("orders_user_created", "userId", "createdAt").including("amount"));
        orders.createIndex(IndexDef.on("orders_pending", "createdAt").where("status", Schema.PENDING));
        pool.checkpoint();
        this.stats = Statistics.analyze(orders, 30_000, config.seed());
        this.syncCluster = new ShardedOrders(ShardedOrders.Config.defaults(ShardedOrders.GlobalMode.SYNC));
        this.asyncCluster = new ShardedOrders(ShardedOrders.Config.defaults(ShardedOrders.GlobalMode.ASYNC));
        java.util.SplittableRandom rng = new java.util.SplittableRandom(config.seed());
        long now = clock.nowMicros();
        int shardedUsers = Math.max(1, config.shardedRows() / 10);
        for (int i = 0; i < config.shardedRows(); i++) {
            long user = 1 + rng.nextInt(shardedUsers);
            long amount = 100 + rng.nextInt(100_000);
            syncCluster.insert(user, amount, now);
            asyncCluster.insert(user, amount, now);
        }
        asyncCluster.deliver(Long.MAX_VALUE / 4);
        registerGauges();
    }

    /** Starts the async index applier (every 2 ms); online builds start their own steps. */
    public void start() {
        if (!config.background()) {
            return;
        }
        background = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "indexing-background");
            t.setDaemon(true);
            return t;
        });
        background.scheduleWithFixedDelay(() -> {
            synchronized (lock) {
                applyIndexUpdates(clock.nowMicros());
            }
        }, 2, 2, TimeUnit.MILLISECONDS);
    }

    /**
     * Applies the async index updates that are due. The lag is measured to this moment and not to
     * the moment a message was due, so an applier that runs late shows in the metric.
     */
    private void applyIndexUpdates(long now) {
        asyncIndexLagMaxMicros = Math.max(asyncIndexLagMaxMicros, asyncCluster.oldestDueAgeMicros(now));
        asyncCluster.deliver(now);
    }

    /** Stops background work: the applier at once, a running online build after its current batch. */
    public void stop() {
        stopped = true;
        if (background != null) {
            background.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ rows

    /**
     * Inserts an order; missing columns are generated.
     *
     * @param body column values ({@code status} by name or code)
     * @return the row and what the insert wrote
     */
    public Map<String, Object> insert(Map<String, Object> body) {
        synchronized (lock) {
            long id = orders.nextId();
            long[] cols = generator.next(id);
            for (Map.Entry<String, Object> e : body.entrySet()) {
                String c = e.getKey();
                if (!Schema.COLUMNS.contains(c)) {
                    throw new IllegalArgumentException("unknown column " + c + "; columns are " + Schema.COLUMNS);
                }
                cols[Schema.index(c)] = value(c, e.getValue());
            }
            if (cols[Schema.index("userId")] < 1 || cols[Schema.index("amount")] < 0) {
                throw new IllegalArgumentException("userId must be positive and amount not negative");
            }
            long entriesBefore = orders.indexEntryWrites();
            BufferPool.Snapshot before = pool.snapshot();
            Row row = orders.insert(cols);
            BufferPool.Snapshot d = pool.snapshot().minus(before);
            long entries = orders.indexEntryWrites() - entriesBefore;
            changed(1);
            countEntryWrites(entries);
            Map<String, Object> out = new LinkedHashMap<>(row.toMap());
            out.put("indexEntriesWritten", entries);
            out.put("pagesTouched", d.logical());
            out.put("pagesFromDisk", d.misses());
            return out;
        }
    }

    /**
     * One order by id.
     *
     * @param id the id
     * @return the row
     */
    public Map<String, Object> get(long id) {
        synchronized (lock) {
            Row r = orders.get(id);
            if (r == null) {
                throw new NoSuchElementException("no order " + id);
            }
            return r.toMap();
        }
    }

    /**
     * Deletes an order (and its index entries).
     *
     * @param id the id
     * @return the deleted row
     */
    public Map<String, Object> delete(long id) {
        synchronized (lock) {
            long entriesBefore = orders.indexEntryWrites();
            Row r = orders.delete(id);
            if (r == null) {
                throw new NoSuchElementException("no order " + id);
            }
            countEntryWrites(orders.indexEntryWrites() - entriesBefore);
            changed(1);
            return r.toMap();
        }
    }

    private void countEntryWrites(long entries) {
        metrics.counter("indexing_index_entry_writes_total", "Index entries written by inserts and removed by deletes")
                .add(entries);
    }

    /**
     * A column value from JSON or a query string: a status by name or code, otherwise a whole
     * number. A number with a fraction or an exponent is refused, never cut off: 19.99 must not
     * be stored as 19.
     *
     * @param column the column (named in the error)
     * @param v      a parsed JSON value or a query-string value
     * @return the stored value
     * @throws IllegalArgumentException if it is not a value of that column
     */
    public static long value(String column, Object v) {
        if (column.equals("status")) {
            return Schema.status(String.valueOf(v));
        }
        try {
            // Json.parse makes whole numbers Long and all others Double, and "1.5" does not parse here
            return v instanceof Long n ? n : Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(column + " must be a whole number");
        }
    }

    // ------------------------------------------------------------------ queries

    /**
     * Parses query-string parameters: {@code col=value} is an equality, {@code col=lo..hi} the
     * range (one at most), {@code select=a,b}.
     *
     * @param params the parameters (others are ignored)
     * @return the query
     */
    public static Query parse(Map<String, String> params) {
        Query q = Query.all();
        for (Map.Entry<String, String> e : params.entrySet()) {
            String c = e.getKey();
            String v = e.getValue();
            if (c.equals("select")) {
                q = q.select(v.isBlank() ? new String[0] : v.split(","));
            } else if (Schema.isColumn(c)) {
                int dots = v.indexOf("..");
                if (dots >= 0) {
                    if (q.rangeColumn() != null) {
                        throw new IllegalArgumentException("only one range predicate is supported");
                    }
                    q = q.between(c, value(c, v.substring(0, dots)), value(c, v.substring(dots + 2)));
                } else {
                    q = q.and(c, value(c, v));
                }
            } else if (!c.equals("limit") && !c.equals("randomPageCost")) {
                throw new IllegalArgumentException("unknown parameter " + c);
            }
        }
        return q;
    }

    /**
     * Plans a query without running it (EXPLAIN).
     *
     * @param q              the query
     * @param randomPageCost cost of a random page read (null for the default 4)
     * @return the query, the chosen plan and the rejected ones
     */
    public Map<String, Object> explain(Query q, Double randomPageCost) {
        synchronized (lock) {
            Planner.Choice c = Planner.plan(q, orders, stats, cost(randomPageCost));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("query", q.describe());
            out.put("plan", c.describe());
            out.put("statistics", statistics());
            return out;
        }
    }

    /**
     * Plans and runs a query (EXPLAIN ANALYZE plus the rows).
     *
     * @param q              the query
     * @param limit          rows to return (all matching rows are counted)
     * @param randomPageCost cost of a random page read (null for the default 4)
     * @return the plan, the measured cost and the rows
     */
    public Map<String, Object> query(Query q, int limit, Double randomPageCost) {
        if (limit < 0 || limit > 1_000) {
            throw new IllegalArgumentException("limit must be 0 to 1000");
        }
        synchronized (lock) {
            Planner.Choice c = Planner.plan(q, orders, stats, cost(randomPageCost));
            Executor.Result r = Executor.run(c.chosen(), q, orders, limit);
            metrics.counter("indexing_query_plans_total", "Queries run, by the access path the planner chose",
                    "plan", c.chosen().kind().label()).inc();
            metrics.counter("indexing_query_pages_total", "Pages read by queries (buffer pool hits and misses)")
                    .add(r.actual().pagesRead());
            metrics.counter("indexing_query_disk_reads_total", "Pages queries had to read from disk")
                    .add(r.actual().pagesFromDisk());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("query", q.describe());
            out.put("plan", c.describe());
            out.put("actual", r.actual().describe());
            out.put("rows", r.rows());
            return out;
        }
    }

    private static CostModel cost(Double randomPageCost) {
        CostModel m = CostModel.postgres();
        if (randomPageCost != null) {
            if (!(randomPageCost >= 0.1 && randomPageCost <= 100)) { // written so that NaN is refused too
                throw new IllegalArgumentException("randomPageCost must be 0.1 to 100");
            }
            m = m.withRandomPage(randomPageCost);
        }
        return m;
    }

    private Map<String, Object> statistics() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("analyzed", stats.analyzed());
        m.put("rowsAtAnalyze", stats.rows());
        m.put("rowsNow", orders.rowCount());
        m.put("changesSinceAnalyze", changesSinceAnalyze);
        return m;
    }

    /**
     * Re-collects planner statistics (ANALYZE).
     *
     * @return the statistics summary
     */
    public Map<String, Object> analyze() {
        synchronized (lock) {
            analyzeNow("manual");
            return statistics();
        }
    }

    private void changed(long n) {
        changesSinceAnalyze += n;
        if (changesSinceAnalyze > Math.max(500, orders.rowCount() / 10)) {
            analyzeNow("auto");
        }
    }

    private void analyzeNow(String why) {
        stats = Statistics.analyze(orders, 30_000, config.seed() + (++analyzeRuns));
        changesSinceAnalyze = 0;
        event("analyze", Map.of("reason", why, "rows", orders.rowCount()));
    }

    // ------------------------------------------------------------------ index DDL

    /** @return every index with its size and state */
    public List<Map<String, Object>> indexes() {
        synchronized (lock) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Table.Index idx : orders.indexes()) {
                out.add(describe(idx));
            }
            return out;
        }
    }

    /**
     * One index.
     *
     * @param name the index
     * @return its description
     */
    public Map<String, Object> index(String name) {
        synchronized (lock) {
            Table.Index idx = orders.index(name);
            if (idx == null) {
                throw new NoSuchElementException("no index " + name);
            }
            return describe(idx);
        }
    }

    private static Map<String, Object> describe(Table.Index idx) {
        Map<String, Object> m = new LinkedHashMap<>(idx.def().describe());
        m.put("state", idx.state().name().toLowerCase());
        BPlusTree.Stats s = idx.tree().stats();
        m.put("entries", s.entries());
        m.put("height", s.height());
        m.put("leafPages", s.leafPages());
        m.put("leafFill", Math.round(s.leafFill() * 1000) / 1000.0);
        IndexBuild b = idx.build() != null ? idx.build() : idx.lastBuild();
        if (b != null) {
            Map<String, Object> build = new LinkedHashMap<>();
            build.put("phase", b.phase().name().toLowerCase());
            build.put("progress", Math.round(b.progress() * 1000) / 1000.0);
            build.put("batches", b.batches());
            build.put("backfilled", b.backfilled());
            build.put("concurrentChangesLogged", b.logged());
            build.put("concurrentChangesApplied", b.applied());
            m.put("build", build);
        }
        return m;
    }

    /**
     * Creates an index.
     *
     * @param def    the definition
     * @param online true: backfill in batches between other statements, then catch up; false:
     *               hold the table for the whole build
     * @return the index (state {@code building} for an online build that has not finished)
     */
    public Map<String, Object> createIndex(IndexDef def, boolean online) {
        if (!online) {
            synchronized (lock) {
                long started = System.nanoTime();
                Table.BuildReport r = orders.createIndex(def);
                event("index_built", Map.of("index", def.name(), "mode", "blocking", "entries", r.entries(),
                        "heldLockMs", (System.nanoTime() - started) / 1_000_000.0));
                metrics.counter("indexing_index_builds_total", "Index builds by mode", "mode", "blocking").inc();
                return describe(orders.index(def.name()));
            }
        }
        IndexBuild build;
        synchronized (lock) {
            build = orders.startOnlineBuild(def, config.buildBatchRows(), true);
            metrics.counter("indexing_index_builds_total", "Index builds by mode", "mode", "online").inc();
            event("index_build_started", Map.of("index", def.name(), "mode", "online",
                    "snapshotMaxId", build.snapshotMaxId()));
        }
        if (background != null) {
            Thread t = new Thread(() -> runBuild(def.name(), build), "index-build-" + def.name());
            t.setDaemon(true);
            t.start();
        }
        return index(def.name());
    }

    private void runBuild(String name, IndexBuild build) {
        while (!stopped) {
            synchronized (lock) {
                if (orders.index(name) == null || orders.index(name).build() != build) {
                    return; // dropped while building
                }
                if (build.step() == IndexBuild.Phase.READY) {
                    event("index_built", Map.of("index", name, "mode", "online", "batches", build.batches(),
                            "concurrentChangesApplied", build.applied()));
                    return;
                }
            }
            try {
                Thread.sleep(config.buildPauseMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Advances every online build by one step (tests, and the service with background work off).
     *
     * @return builds still running
     */
    public int stepBuilds() {
        synchronized (lock) {
            int running = 0;
            for (Table.Index idx : orders.indexes()) {
                if (idx.state() == Table.IndexState.BUILDING
                        && idx.build().step() != IndexBuild.Phase.READY) {
                    running++;
                }
            }
            return running;
        }
    }

    /**
     * Rebuilds an index (REINDEX).
     *
     * @param name the index
     * @return what the rebuild cost and the index afterwards
     */
    public Map<String, Object> rebuild(String name) {
        synchronized (lock) {
            if (orders.index(name) == null) {
                throw new NoSuchElementException("no index " + name);
            }
            BPlusTree.Stats before = orders.index(name).tree().stats();
            Table.BuildReport r = orders.rebuild(name);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("index", name);
            out.put("leafPagesBefore", before.leafPages());
            out.put("leafPagesAfter", orders.index(name).tree().stats().leafPages());
            out.put("pagesWritten", r.pagesWritten());
            out.put("after", describe(orders.index(name)));
            event("index_rebuilt", Map.of("index", name, "leafPagesBefore", before.leafPages(),
                    "leafPagesAfter", orders.index(name).tree().stats().leafPages()));
            return out;
        }
    }

    /**
     * Drops an index.
     *
     * @param name the index
     */
    public void dropIndex(String name) {
        synchronized (lock) {
            orders.dropIndex(name);
            event("index_dropped", Map.of("index", name));
        }
    }

    /**
     * Checks an index against the rows.
     *
     * @param name the index
     * @return null if consistent, otherwise the difference
     */
    public String verify(String name) {
        synchronized (lock) {
            return orders.verifyIndex(name);
        }
    }

    // ------------------------------------------------------------------ sharded

    /**
     * Inserts an order into the sharded cluster (written to both the sync and the async copy).
     *
     * @param userId the user
     * @param amount cents
     * @return the id and the shards each kind of index wrote before acknowledging
     */
    public Map<String, Object> shardedInsert(long userId, long amount) {
        if (userId < 1 || amount < 0) {
            throw new IllegalArgumentException("userId must be positive and amount not negative");
        }
        synchronized (lock) {
            long now = clock.nowMicros();
            applyIndexUpdates(now);
            ShardedOrders.WriteResult s = syncCluster.insert(userId, amount, now);
            ShardedOrders.WriteResult a = asyncCluster.insert(userId, amount, now);
            if (!s.ok() || !a.ok()) {
                throw new IllegalStateException(s.ok() ? a.error() : s.error());
            }
            metrics.counter("indexing_sharded_inserts_total", "Inserts into the sharded table").inc();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", s.id());
            out.put("userId", userId);
            out.put("amount", amount);
            out.put("homeShard", syncCluster.map().shardOf(s.id()));
            out.put("indexShard", syncCluster.map().shardOf(userId));
            out.put("shardsWrittenLocal", 1);
            out.put("shardsWrittenGlobalSync", s.shards().size());
            out.put("shardsWrittenGlobalAsync", a.shards().size());
            return out;
        }
    }

    /**
     * Orders of a user in the sharded cluster.
     *
     * @param userId the user
     * @param index  {@code local}, {@code global} (async) or {@code global-sync}
     * @param covering answer from the global index entries alone (no row fetch)
     * @return rows and the shards asked
     */
    public Map<String, Object> shardedQuery(long userId, String index, boolean covering) {
        synchronized (lock) {
            applyIndexUpdates(clock.nowMicros());
            ShardedOrders.QueryResult r = switch (index) {
                case "local" -> syncCluster.queryLocal(userId, false);
                case "global" -> asyncCluster.queryGlobal(userId, covering);
                case "global-sync" -> syncCluster.queryGlobal(userId, covering);
                default -> throw new IllegalArgumentException("index must be local, global or global-sync");
            };
            if (r.error() != null) {
                throw new IllegalStateException(r.error());
            }
            metrics.counter("indexing_sharded_queries_total", "Queries by user on the sharded table", "index", index)
                    .inc();
            metrics.counter("indexing_sharded_shards_touched_total", "Shards asked by queries on the sharded table",
                    "index", index).add(r.shardsTouched().size());
            List<Map<String, Object>> rows = new ArrayList<>();
            for (ShardedOrders.Order o : r.rows()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", o.id());
                m.put("userId", o.userId());
                m.put("amount", o.amount());
                rows.add(m);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("userId", userId);
            out.put("index", index);
            out.put("consistency", index.equals("global") ? "eventual (async index)" : "read-your-writes");
            out.put("shardsTouched", r.shardsTouched().size());
            out.put("indexEntries", r.indexEntries());
            out.put("pendingIndexUpdates", index.equals("global") ? asyncCluster.pending() : 0);
            out.put("count", rows.size());
            out.put("rows", rows);
            return out;
        }
    }

    // ------------------------------------------------------------------ stats and metrics

    /** @return table, buffer pool, planner statistics and sharded cluster numbers */
    public Map<String, Object> stats() {
        synchronized (lock) {
            Map<String, Object> m = new LinkedHashMap<>();
            Map<String, Object> table = new LinkedHashMap<>();
            table.put("rows", orders.rowCount());
            table.put("heapPages", orders.heapPageCount());
            table.put("rowsPerPage", orders.rowsPerPage());
            table.put("indexEntryWrites", orders.indexEntryWrites());
            m.put("table", table);
            Map<String, Object> bp = new LinkedHashMap<>();
            bp.put("capacityPages", pool.capacity());
            bp.put("cachedPages", pool.size());
            bp.put("dirtyPages", pool.dirtyPages());
            bp.put("hits", pool.hits());
            bp.put("misses", pool.misses());
            bp.put("evictions", pool.evictions());
            m.put("bufferPool", bp);
            m.put("statistics", statistics());
            Map<String, Object> sh = new LinkedHashMap<>();
            sh.put("shards", syncCluster.shardCount());
            sh.put("rows", syncCluster.rows());
            sh.put("crossShardWritesGlobalSync", syncCluster.crossShardWrites());
            sh.put("pendingAsyncIndexUpdates", asyncCluster.pending());
            sh.put("asyncIndexLagMaxMs", asyncIndexLagMaxMicros / 1000.0);
            m.put("sharded", sh);
            return m;
        }
    }

    private void registerGauges() {
        metrics.gauge("indexing_table_rows", "Rows in the orders table", () -> {
            synchronized (lock) {
                return orders.rowCount();
            }
        });
        metrics.gauge("indexing_buffer_pool_pages", "Buffer pool pages by state", () -> {
            synchronized (lock) {
                return List.of(new Metrics.Sample(Map.of("state", "cached"), pool.size()),
                        new Metrics.Sample(Map.of("state", "dirty"), pool.dirtyPages()),
                        new Metrics.Sample(Map.of("state", "capacity"), pool.capacity()));
            }
        });
        metrics.gauge("indexing_buffer_pool_hit_ratio", "Buffer pool hits / page reads since start", () -> {
            synchronized (lock) {
                long all = pool.logicalReads();
                return all == 0 ? 1.0 : (double) pool.hits() / all;
            }
        });
        metrics.gauge("indexing_index_entries", "Entries per index", () -> indexGauge(s -> s.entries()));
        metrics.gauge("indexing_index_leaf_pages", "Leaf pages per index", () -> indexGauge(s -> s.leafPages()));
        metrics.gauge("indexing_index_leaf_fill_ratio", "Average leaf fill per index (bloat shows as a low fill)",
                () -> indexGauge(BPlusTree.Stats::leafFill));
        metrics.gauge("indexing_index_build_progress", "Online build progress, 0 to 1 (1 only when the index is ready)", () -> {
            synchronized (lock) {
                List<Metrics.Sample> out = new ArrayList<>();
                for (Table.Index idx : orders.indexes()) {
                    double p = idx.state() == Table.IndexState.READY ? 1.0 : idx.build().progress();
                    out.add(new Metrics.Sample(Map.of("index", idx.def().name()), p));
                }
                return out;
            }
        });
        metrics.gauge("indexing_planner_changes_since_analyze", "Rows changed since statistics were collected", () -> {
            synchronized (lock) {
                return changesSinceAnalyze;
            }
        });
        metrics.gauge("indexing_global_index_pending_updates", "Async global index updates not applied yet", () -> {
            synchronized (lock) {
                return asyncCluster.pending();
            }
        });
        metrics.gauge("indexing_global_index_oldest_pending_seconds", "Age of the oldest unapplied index update",
                () -> {
                    synchronized (lock) {
                        return asyncCluster.oldestPendingAgeMicros(clock.nowMicros()) / 1e6;
                    }
                });
        metrics.gauge("indexing_global_index_lag_max_seconds", "Longest write-to-index delay seen", () -> {
            synchronized (lock) {
                return asyncIndexLagMaxMicros / 1e6;
            }
        });
    }

    private List<Metrics.Sample> indexGauge(java.util.function.ToDoubleFunction<BPlusTree.Stats> f) {
        synchronized (lock) {
            List<Metrics.Sample> out = new ArrayList<>();
            for (Table.Index idx : orders.indexes()) {
                out.add(new Metrics.Sample(Map.of("index", idx.def().name()), f.applyAsDouble(idx.tree().stats())));
            }
            return out;
        }
    }

    private void event(String msg, Map<String, Object> fields) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", Instant.now().toString());
        line.put("level", "INFO");
        line.put("msg", msg);
        line.putAll(fields);
        log.accept(Json.write(line));
    }

    /** @return the table (tests) */
    Table table() {
        return orders;
    }
}
