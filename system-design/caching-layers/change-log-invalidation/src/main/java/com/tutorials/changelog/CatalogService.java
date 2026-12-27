package com.tutorials.changelog;

import com.tutorials.changelog.app.AppServer;
import com.tutorials.changelog.cache.CacheCluster;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.consistency.Audit;
import com.tutorials.changelog.consistency.StalenessTracker;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.CommitLog;
import com.tutorials.changelog.db.Database;
import com.tutorials.changelog.http.Json;
import com.tutorials.changelog.invalidation.Checkpoint;
import com.tutorials.changelog.invalidation.CheckpointStore;
import com.tutorials.changelog.invalidation.Invalidator;
import com.tutorials.changelog.invalidation.LogLag;
import com.tutorials.changelog.metrics.LatencyHistogram;
import com.tutorials.changelog.metrics.PrometheusText;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.Latency;
import com.tutorials.changelog.support.Pause;
import com.tutorials.changelog.support.SimulatedCrash;
import com.tutorials.changelog.support.TimeSource;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * A product catalogue behind a cache cluster: app server, database with a commit log, and an
 * invalidator that runs on its own thread. It can be broken on purpose while it runs.
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogService implements AutoCloseable {

    /**
     * Sizes and settings.
     *
     * @param nodes       cache nodes
     * @param partitions  commit log partitions
     * @param node        settings of a cache node
     * @param invalidator settings of the invalidator
     * @param latency     modelled round trips
     */
    public record Config(int nodes, int partitions, CacheNode.Config node, Invalidator.Config invalidator,
                         Latency latency) {

        /** @return 3 nodes, 4 partitions, standard settings and latency */
        public static Config standard() {
            return new Config(3, 4, CacheNode.Config.standard(), Invalidator.Config.standard(), Latency.standard());
        }
    }

    /**
     * Records that each log partition keeps. A log that only grows would fill the memory in the end;
     * an invalidator that falls further behind than this flushes the cache nodes.
     */
    public static final int LOG_RETENTION = 10_000;

    private final Config config;
    private final TimeSource clock;
    private final Pause pause;
    private final Consumer<String> log;
    private final Database db;
    private final CacheCluster cluster;
    private final CheckpointStore store = new CheckpointStore();
    private final StalenessTracker tracker = new StalenessTracker(100);
    private final AppServer app;
    private final LatencyHistogram readTimes = new LatencyHistogram(1 << 16);
    private final Map<AppServer.Source, LatencyHistogram> bySource = new LinkedHashMap<>();
    private final AtomicReference<CrashPlan> nextWrite = new AtomicReference<>(CrashPlan.none());
    private Invalidator invalidator;
    private boolean running;
    private Thread thread;

    /**
     * Builds the service. The invalidator exists but its thread starts with {@link #start}.
     *
     * @param config sizes and settings
     * @param clock  the time
     * @param pause  how to wait
     * @param log    receives one JSON line per event
     */
    public CatalogService(Config config, TimeSource clock, Pause pause, Consumer<String> log) {
        this.config = config;
        this.clock = clock;
        this.pause = pause;
        this.log = log;
        this.db = new Database(config.partitions(), clock);
        this.cluster = new CacheCluster(config.nodes(), config.node());
        this.app = new AppServer(db, cluster, clock, pause, config.latency(), 1, tracker::committed);
        for (AppServer.Source s : AppServer.Source.values()) {
            bySource.put(s, new LatencyHistogram(1));
        }
        startInvalidator(0);
    }

    /** Starts the thread that runs one invalidator round per millisecond. */
    public void start() {
        thread = Thread.ofPlatform().daemon().name("invalidator").start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                round();
                pause.micros(1_000);
            }
        });
    }

    /** Stops that thread, if it was started. */
    @Override
    public void close() {
        if (thread != null) {
            thread.interrupt();
        }
    }

    // ---- requests ------------------------------------------------------------------------------

    /**
     * Reads a key through the cache.
     *
     * @param key an item or category key
     * @return the answer
     */
    public AppServer.Answer read(String key) {
        long began = clock.micros();
        AppServer.Answer answer = app.read(key);
        tracker.read(key, answer.version(), began);
        long took = clock.micros() - began;
        readTimes.record(took);
        bySource.get(answer.source()).record(took);
        return answer;
    }

    /**
     * Writes an item.
     *
     * @param id         item id
     * @param category   category or null to keep it
     * @param value      data
     * @param deleteKeys true: the app server deletes the cache keys as well
     * @return the change
     * @throws SimulatedCrash if a crash was asked for with {@link #crashNextWrite}
     */
    public Change write(String id, String category, String value, boolean deleteKeys) {
        Change change = app.write(id, category, value, deleteKeys, nextWrite.getAndSet(CrashPlan.none()));
        dropOldRecords(change);
        return change;
    }

    /**
     * Deletes an item.
     *
     * @param id         item id
     * @param deleteKeys as in {@link #write}
     * @return the change, or empty if there was no such item
     */
    public Optional<Change> remove(String id, boolean deleteKeys) {
        Optional<Change> change = app.remove(id, deleteKeys);
        change.ifPresent(this::dropOldRecords);
        return change;
    }

    private void dropOldRecords(Change newest) {
        db.log(newest.partition()).truncateBefore(newest.position() + 1 - LOG_RETENTION);
    }

    /**
     * @param key cache key
     * @return name of the node that holds it
     */
    public String nodeOf(String key) {
        return cluster.owner(key).id();
    }

    // ---- breaking things -----------------------------------------------------------------------

    /**
     * The app server that handles the next {@link #write} dies on the way. Deletes of items are not hit.
     *
     * @param step at which step, from 1 (2 is right after the commit)
     */
    public void crashNextWrite(int step) {
        nextWrite.set(CrashPlan.atStep(step));
    }

    /** Kills the invalidator. What it had not saved is lost. */
    public synchronized void stopInvalidator() {
        running = false;
        event("invalidator stopped");
    }

    /**
     * Starts a new invalidator from the saved position.
     *
     * @param crashAtStep it dies at this step; 0 for never
     */
    public synchronized void startInvalidator(int crashAtStep) {
        CrashPlan plan = crashAtStep == 0 ? CrashPlan.none() : CrashPlan.atStep(crashAtStep);
        invalidator = new Invalidator(db, cluster, store, config.invalidator(), plan);
        running = true;
        event("invalidator started");
    }

    /** One round of the invalidator, if it is running. */
    public synchronized void round() {
        if (!running) {
            return;
        }
        try {
            invalidator.pump(clock.micros());
        } catch (SimulatedCrash crash) {
            running = false;
            event("invalidator " + crash.getMessage());
        } catch (RuntimeException bug) {
            // Whatever it was, its state can no longer be trusted. It counts as dead, so that
            // invalidator_up tells the truth and the next one starts from the saved position.
            running = false;
            event("invalidator failed: " + bug);
        }
    }

    /**
     * Runs rounds until every committed change is settled.
     *
     * @return false if the invalidator is not running or dies before that
     */
    public boolean drain() {
        while (isInvalidatorRunning()) {
            round();
            if (lag().records() == 0) {
                return true;
            }
            pause.micros(1_000);
        }
        return false;
    }

    /** @return true unless it was stopped or died */
    public synchronized boolean isInvalidatorRunning() {
        return running;
    }

    /**
     * Cuts a cache node off, heals the cut, or restarts the node with empty memory.
     *
     * @param id     node name
     * @param action {@code cut}, {@code heal} or {@code restart}
     */
    public void node(String id, String action) {
        CacheNode node = cluster.node(id);
        switch (action) {
            case "cut" -> node.cut();
            case "heal" -> node.heal();
            case "restart" -> node.restart();
            default -> throw new IllegalArgumentException("use cut, heal or restart");
        }
        event(id + " " + action);
    }

    /** Removes everything from the commit log, as when its retention time is over. */
    public void truncateLog() {
        for (int p = 0; p < db.partitions(); p++) {
            CommitLog partition = db.log(p);
            partition.truncateBefore(partition.next());
        }
        event("commit log truncated");
    }

    private void event(String what) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("msg", what);
        line.put("atMicros", clock.micros());
        log.accept(Json.write(line));
    }

    // ---- looking at it -------------------------------------------------------------------------

    /** @return cached keys and the ones that differ from the database */
    public Map<String, Object> check() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cachedKeys", Audit.cachedKeys(cluster));
        out.put("staleKeys", Audit.staleKeys(db, cluster, clock.micros()));
        return out;
    }

    private synchronized LogLag lag() {
        List<Long> positions = Collections.nCopies(db.partitions(), 0L);
        Checkpoint saved = store.load();
        if (running) {
            positions = invalidator.positions();
        } else if (saved != null) {
            positions = saved.positions();
        }
        return LogLag.of(db, positions, clock.micros());
    }

    private synchronized Invalidator current() {
        return invalidator;
    }

    /** @return state and counters */
    public Map<String, Object> stats() {
        LogLag lag = lag();
        Invalidator.Stats s = current().stats();
        Map<String, Object> inv = new LinkedHashMap<>();
        inv.put("running", isInvalidatorRunning());
        inv.put("lagRecords", lag.records());
        inv.put("lagMs", lag.ageMicros() / 1_000.0);
        inv.put("packets", s.packets());
        inv.put("deletes", s.deletes());
        inv.put("hints", s.hints());
        inv.put("nodeFlushes", s.nodeFlushes());
        inv.put("positionSaves", store.saves());
        Map<String, Object> nodes = new LinkedHashMap<>();
        for (CacheNode n : cluster.nodes()) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("reachable", n.isReachable());
            one.put("open", n.isOpen());
            one.put("entries", n.entries().size());
            one.put("tombstones", n.tombstones());
            one.put("refusedFills", n.stats().refusedFills());
            nodes.put(n.id(), one);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invalidator", inv);
        out.put("nodes", nodes);
        out.put("staleReads", tracker.staleReads());
        out.put("longestStaleMs", tracker.longestMicros() / 1_000.0);
        out.put("databaseReads", db.reads());
        out.put("databaseWrites", db.writes());
        return out;
    }

    /** @return every metric in the Prometheus text format */
    public String metrics() {
        LogLag lag = lag();
        Invalidator inv = current();
        Invalidator.Stats s = inv.stats();
        CacheNode.Stats c = cluster.stats();
        PrometheusText out = new PrometheusText();
        out.metric("catalog_reads_total", "counter", "Reads by where they were answered");
        bySource.forEach((source, h) -> out.sample("catalog_reads_total", "source=\"" + label(source) + "\"",
                h.count()));
        out.histogram("catalog_read_seconds", "Read latency", readTimes);
        single(out, "catalog_stale_reads_total", "counter", "Reads older than a commit before the read began",
                tracker.staleReads());
        single(out, "catalog_longest_stale_seconds", "gauge", "Largest age of a stale read",
                tracker.longestMicros() / 1e6);
        single(out, "app_deletes_total", "counter", "Cache deletes sent by app servers", app.deletesSent());
        single(out, "app_deletes_failed_total", "counter", "App deletes that did not reach their node",
                app.deletesFailed());
        single(out, "invalidator_up", "gauge", "1 when the invalidator is running", isInvalidatorRunning() ? 1 : 0);
        single(out, "invalidator_log_lag_records", "gauge", "Committed changes that are not settled", lag.records());
        single(out, "invalidator_log_lag_seconds", "gauge", "Age of the oldest change that is not settled",
                lag.ageMicros() / 1e6);
        out.histogram("invalidation_delay_seconds", "Commit to acknowledged cache delete", inv.delays());
        single(out, "invalidator_packets_total", "counter", "Delete packets sent", s.packets());
        single(out, "invalidator_deletes_total", "counter", "Deletes in those packets", s.deletes());
        single(out, "invalidator_failed_packets_total", "counter", "Packets a node did not take", s.failedPackets());
        single(out, "invalidator_hints", "gauge", "Deletes kept for nodes that are away", s.hints());
        single(out, "invalidator_node_flushes_total", "counter", "Nodes flushed after missing too much",
                s.nodeFlushes());
        single(out, "invalidator_log_truncations_total", "counter", "Times the saved position was gone from the log",
                s.truncations());
        out.metric("cache_deletes_total", "counter", "Deletes by what they did")
                .sample("cache_deletes_total", "result=\"removed\"", c.removed())
                .sample("cache_deletes_total", "result=\"kept_newer\"", c.keptNewer())
                .sample("cache_deletes_total", "result=\"not_cached\"", c.notCached());
        single(out, "cache_refused_fills_total", "counter", "Fills refused as too old", c.refusedFills());
        out.metric("cache_node_open", "gauge", "1 when the node serves");
        cluster.nodes().forEach(n -> out.sample("cache_node_open", "node=\"" + n.id() + "\"",
                n.isReachable() && n.isOpen() ? 1 : 0));
        out.metric("cache_entries", "gauge", "Entries held");
        cluster.nodes().forEach(n -> out.sample("cache_entries", "node=\"" + n.id() + "\"", n.entries().size()));
        single(out, "db_reads_total", "counter", "Database reads", db.reads());
        single(out, "db_writes_total", "counter", "Database commits", db.writes());
        return out.text();
    }

    private static void single(PrometheusText out, String name, String type, String help, double value) {
        out.metric(name, type, help).sample(name, "", value);
    }

    /**
     * @param source where a read was answered
     * @return its name in JSON and metrics
     */
    public static String label(AppServer.Source source) {
        return source.name().toLowerCase(java.util.Locale.ROOT);
    }
}
