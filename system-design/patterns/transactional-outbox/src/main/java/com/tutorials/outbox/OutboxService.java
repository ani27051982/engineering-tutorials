package com.tutorials.outbox;

import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.consumer.InboxConsumer;
import com.tutorials.outbox.metrics.Counter;
import com.tutorials.outbox.metrics.LatencyHistogram;
import com.tutorials.outbox.metrics.Metrics;
import com.tutorials.outbox.order.BackPressure;
import com.tutorials.outbox.order.OrderService;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.outbox.OutboxStats;
import com.tutorials.outbox.relay.CdcRelay;
import com.tutorials.outbox.relay.PartitionLeases;
import com.tutorials.outbox.relay.PollingRelay;
import com.tutorials.outbox.relay.PublishObserver;
import com.tutorials.outbox.relay.RelayConfig;
import com.tutorials.outbox.relay.SlotBacklog;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.DbStats;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.support.Backoff;
import com.tutorials.outbox.support.TimeSource;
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
 * The whole lesson wired together, as the HTTP service runs it: the order service and the
 * partitioned outbox in one database, polling relays that share the partitions through
 * leases (or one log-tailing relay), the broker, and an inbox consumer with its own
 * database.
 *
 * <p>{@link #pump()} runs one round of background work (heartbeats, one poll of every owned
 * partition, the consumer, the cleanup job). The server calls it from a scheduler thread
 * every few milliseconds; tests call it directly, so they need no sleeps.
 *
 * @author Animesh Kumar Dubey
 */
public final class OutboxService {

    /**
     * Configuration.
     *
     * @param partitions         outbox partitions (and broker partitions)
     * @param relays             polling relays (ignored in CDC mode)
     * @param mode               polling or log tailing
     * @param relayConfig        claim batch, lease and back-off
     * @param partitionLeaseMs   partition ownership lease
     * @param heartbeatMs        how often relays heartbeat
     * @param retentionMs        sent rows are deleted after this long
     * @param backPressureHigh   refuse writes from this many pending events
     * @param backPressureLow    accept writes again at this many
     * @param inboxRetentionMs   the consumer's inbox rows are deleted after this long
     */
    public record Settings(int partitions, int relays, Outbox.Mode mode, RelayConfig relayConfig,
                           long partitionLeaseMs, long heartbeatMs, long retentionMs, long backPressureHigh,
                           long backPressureLow, long inboxRetentionMs) {

        /** @return 16 partitions, 3 polling relays, 3 s partition leases, 1 min retention, 10 min in the inbox */
        public static Settings defaults() {
            return new Settings(16, 3, Outbox.Mode.POLLING, new RelayConfig(100, 5_000, new Backoff(50, 5_000)),
                    3_000, 1_000, 60_000, 50_000, 40_000, 600_000);
        }

        /**
         * @param newMode polling or log tailing
         * @return a copy with another mode
         */
        public Settings withMode(Outbox.Mode newMode) {
            return new Settings(partitions, relays, newMode, relayConfig, partitionLeaseMs, heartbeatMs, retentionMs,
                    backPressureHigh, backPressureLow, inboxRetentionMs);
        }

        /**
         * @param high refuse writes from this many pending rows
         * @param low  accept again at this many
         * @return a copy with other back-pressure marks
         */
        public Settings withBackPressure(long high, long low) {
            return new Settings(partitions, relays, mode, relayConfig, partitionLeaseMs, heartbeatMs, retentionMs,
                    high, low, inboxRetentionMs);
        }
    }

    private final Settings settings;
    private final TimeSource clock;
    private final Database db;
    private final Outbox outbox;
    private final OrderService orders;
    private final MessageBroker broker;
    private final List<PollingRelay> relays = new ArrayList<>();
    private final PartitionLeases leases;
    private final CdcRelay cdc;
    private final SlotBacklog slotBacklog;
    private final InboxConsumer consumer;
    private final Map<String, List<Integer>> owned = new LinkedHashMap<>();
    private final Map<String, Long> lastHeartbeat = new LinkedHashMap<>();
    private final Counter published;
    private final LatencyHistogram publishLag;
    private final Consumer<String> log;
    private long lastCleanup;
    private long cleanups;
    private long pumps;
    private ScheduledExecutorService scheduler;

    /**
     * Wires everything.
     *
     * @param settings configuration
     * @param clock    time source
     * @param metrics  registry the service adds its metrics to
     * @param log      receives structured JSON log lines (relay crashes, rebalances)
     */
    public OutboxService(Settings settings, TimeSource clock, Metrics metrics, Consumer<String> log) {
        this.settings = settings;
        this.clock = clock;
        this.log = log;
        this.db = new Database(clock);
        this.outbox = new Outbox(db, settings.partitions(), settings.mode());
        this.broker = new MessageBroker(clock, settings.partitions());
        this.consumer = new InboxConsumer("shipping", clock, 3);
        this.published = metrics.counter("outbox_events_published_total", "Events acknowledged by the broker");
        this.publishLag = metrics.histogram("outbox_publish_lag_seconds", "Commit to broker acknowledgement");
        PublishObserver observer = m -> {
            published.inc();
            publishLag.record(Math.max(0, m.publishedAtMs() - m.createdAtMs()) * 1000);
        };
        this.leases = new PartitionLeases(db, settings.partitions(), settings.partitionLeaseMs(),
                settings.partitionLeaseMs());
        if (settings.mode() == Outbox.Mode.CDC) {
            this.cdc = new CdcRelay("cdc-1", outbox, broker, "outbox_slot", 2_000, observer,
                    settings.relayConfig().backoff(), 1_000);
            this.slotBacklog = new SlotBacklog(db, "outbox_slot", settings.partitions());
        } else {
            this.cdc = null;
            this.slotBacklog = null;
            for (int i = 1; i <= settings.relays(); i++) {
                PollingRelay r = new PollingRelay("relay-" + i, outbox, broker, settings.relayConfig(), 1000 + i,
                        observer);
                relays.add(r);
                leases.join(r.id());
            }
        }
        // In CDC mode the outbox table is always empty: the backlog is what waits in the log.
        this.orders = new OrderService(db, outbox, new BackPressure(settings.backPressureHigh(),
                settings.backPressureLow()), slotBacklog == null ? outbox::pendingCount : slotBacklog::pendingCount);
        registerGauges(metrics);
    }

    /** The outbox counters; in CDC mode the pending part comes from the log behind the slot. */
    private OutboxStats outboxStats(long now) {
        OutboxStats table = outbox.stats(now);
        return slotBacklog == null ? table : slotBacklog.stats(table, now);
    }

    private void registerGauges(Metrics metrics) {
        metrics.gauge("outbox_pending_rows", "Events not yet published, per partition", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            OutboxStats s = outboxStats(clock.millis());
            for (int p = 0; p < s.pendingPerPartition().size(); p++) {
                out.add(new Metrics.Sample(Map.of("partition", String.valueOf(p)), s.pendingPerPartition().get(p)));
            }
            return out;
        });
        metrics.gauge("outbox_oldest_pending_age_seconds", "Age of the oldest event not yet published (page on this)",
                () -> outboxStats(clock.millis()).oldestPendingAgeMs() / 1000.0);
        metrics.gauge("outbox_dead_letter_rows", "Rows in outbox_dlq", outbox::deadLetteredCount);
        metrics.gauge("outbox_sent_rows_not_deleted", "Sent rows waiting for the cleanup job",
                () -> outbox.stats(clock.millis()).sentNotDeleted());
        metrics.gauge("outbox_broker_duplicates", "Messages stored more than once by the broker (cumulative)",
                broker::duplicates);
        metrics.gauge("outbox_consumer_applied", "Effects applied by the inbox consumer (cumulative)",
                consumer::applied);
        metrics.gauge("outbox_consumer_duplicates_skipped", "Duplicates the inbox skipped (cumulative)",
                consumer::duplicatesSkipped);
        metrics.gauge("outbox_consumer_duplicate_applies", "Effects applied twice (must be 0)",
                consumer::duplicateApplies);
        metrics.gauge("outbox_db_statements", "Statements run by the outbox database (cumulative)",
                () -> db.stats().statements());
        metrics.gauge("outbox_db_rows_scanned", "Rows visited by claim and cleanup scans (cumulative)",
                () -> db.stats().rowsScanned());
        metrics.gauge("outbox_wal_records", "Write-ahead log records kept", () -> db.wal().size());
        metrics.gauge("outbox_backpressure_engaged", "1 while writes are refused",
                () -> orders.refusingWrites() ? 1 : 0);
    }

    /** @return the order service */
    public OrderService orders() {
        return orders;
    }

    /** @return the outbox */
    public Outbox outbox() {
        return outbox;
    }

    /** @return the broker */
    public MessageBroker broker() {
        return broker;
    }

    /** @return the inbox consumer */
    public InboxConsumer consumer() {
        return consumer;
    }

    /** @return the database */
    public Database db() {
        return db;
    }

    /** @return the settings */
    public Settings settings() {
        return settings;
    }

    /**
     * One round of background work.
     *
     * @return what happened, for {@code POST /admin/pump}
     */
    public synchronized Map<String, Object> pump() {
        pumps++;
        long now = clock.millis();
        int sent = 0;
        List<String> crashedNow = new ArrayList<>();
        for (PollingRelay r : relays) {
            if (r.isCrashed()) {
                continue;
            }
            try {
                Long last = lastHeartbeat.get(r.id());
                if (last == null || now - last >= settings.heartbeatMs()) {
                    List<Integer> before = owned.getOrDefault(r.id(), List.of());
                    List<Integer> after = leases.heartbeat(r.id());
                    owned.put(r.id(), after);
                    lastHeartbeat.put(r.id(), now);
                    if (!before.equals(after)) {
                        logLine("partitions assigned", Map.of("relay", r.id(), "partitions", after));
                    }
                }
                sent += r.pollAll(owned.getOrDefault(r.id(), List.of()));
            } catch (SimulatedCrashException e) {
                crashedNow.add(r.id());
                logLine("relay crashed", Map.of("relay", r.id(), "error", e.getMessage()));
            }
        }
        if (cdc != null && !cdc.isCrashed()) {
            try {
                sent += cdc.step();
            } catch (SimulatedCrashException e) {
                crashedNow.add(cdc.id());
                logLine("relay crashed", Map.of("relay", cdc.id(), "error", e.getMessage()));
            }
        }
        int consumed = consumer.drain(broker, 4);
        int cleaned = 0;
        if (now - lastCleanup >= 1_000) {
            lastCleanup = now;
            cleaned = outbox.cleanup(now, settings.retentionMs(), 1_000);
            if (++cleanups % 10 == 0) {
                db.checkpoint(); // truncates the log (up to the CDC slot in CDC mode)
                // The consumer's database grows too: old inbox rows (the sequence check still
                // catches later duplicates) and its own log.
                consumer.cleanupInbox(now, settings.inboxRetentionMs());
                consumer.db().checkpoint();
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("markedSent", sent);
        out.put("consumed", consumed);
        out.put("cleanedUp", cleaned);
        out.put("crashed", crashedNow);
        return out;
    }

    /**
     * Crashes a relay.
     *
     * @param relayId relay id
     */
    public synchronized void crashRelay(String relayId) {
        if (cdc != null && cdc.id().equals(relayId)) {
            cdc.crashAfterNextPublish();
            return;
        }
        relay(relayId).crash();
        logLine("relay crashed", Map.of("relay", relayId, "error", "crashed on request"));
    }

    /**
     * Restarts a crashed relay.
     *
     * @param relayId relay id
     */
    public synchronized void restartRelay(String relayId) {
        if (cdc != null && cdc.id().equals(relayId)) {
            cdc.restart();
            return;
        }
        relay(relayId).restart();
        lastHeartbeat.remove(relayId);
    }

    private PollingRelay relay(String relayId) {
        return relays.stream().filter(r -> r.id().equals(relayId)).findFirst()
                .orElseThrow(() -> new NoSuchElementException("no relay " + relayId));
    }

    /** @return the {@code GET /outbox/stats} body */
    public synchronized Map<String, Object> stats() {
        long now = clock.millis();
        OutboxStats s = outboxStats(now);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", settings.mode().name());
        out.put("partitions", settings.partitions());
        Map<String, Object> table = new LinkedHashMap<>();
        table.put("pending", s.pending());
        table.put("sentNotDeleted", s.sentNotDeleted());
        table.put("deadLettered", s.deadLettered());
        table.put("oldestPendingAgeMs", s.oldestPendingAgeMs());
        table.put("pendingPerPartition", s.pendingPerPartition());
        table.put("backPressureEngaged", orders.refusingWrites());
        table.put("writesRefused", orders.backPressure().refused());
        out.put("outbox", table);
        List<Object> relayStats = new ArrayList<>();
        for (PollingRelay r : relays) {
            Map<String, Object> m = new LinkedHashMap<>(r.stats());
            m.put("ownedPartitions", r.isCrashed() ? List.of() : leases.owned(r.id()));
            relayStats.add(m);
        }
        if (cdc != null) {
            relayStats.add(cdc.stats());
        }
        out.put("relays", relayStats);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("down", broker.isDown());
        b.put("accepted", broker.accepted());
        b.put("distinctEvents", broker.distinctEvents());
        b.put("duplicates", broker.duplicates());
        out.put("broker", b);
        out.put("consumer", consumer.stats());
        DbStats d = db.stats();
        Map<String, Object> dbm = new LinkedHashMap<>();
        dbm.put("statements", d.statements());
        dbm.put("scans", d.scans());
        dbm.put("rowsScanned", d.rowsScanned());
        dbm.put("commits", d.commits());
        dbm.put("conflicts", d.conflicts());
        dbm.put("walRecords", d.walRecords());
        out.put("database", dbm);
        out.put("pumps", pumps);
        return out;
    }

    /**
     * Runs {@link #pump()} on a background thread.
     *
     * @param periodMs delay between rounds
     */
    public synchronized void start(long periodMs) {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "outbox-pump");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                pump();
            } catch (RuntimeException e) {
                logLine("pump failed", Map.of("error", String.valueOf(e)));
            }
        }, 0, periodMs, TimeUnit.MILLISECONDS);
    }

    /** Stops the background thread. */
    public void stop() {
        ScheduledExecutorService s;
        synchronized (this) {
            s = scheduler;
            scheduler = null;
        }
        if (s != null) {
            s.shutdownNow();
            try {
                s.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void logLine(String msg, Map<String, Object> fields) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", java.time.Instant.ofEpochMilli(clock.millis()).toString());
        line.put("level", msg.contains("crash") || msg.contains("failed") ? "WARN" : "INFO");
        line.put("msg", msg);
        line.putAll(fields);
        log.accept(com.tutorials.outbox.http.Json.write(line));
    }
}
