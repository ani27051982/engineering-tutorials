package com.tutorials.outbox.loadtest;

import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.consumer.InboxConsumer;
import com.tutorials.outbox.consumer.NaiveConsumer;
import com.tutorials.outbox.order.BackPressure;
import com.tutorials.outbox.order.BackPressureException;
import com.tutorials.outbox.order.OrderResult;
import com.tutorials.outbox.order.OrderService;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.relay.CdcRelay;
import com.tutorials.outbox.relay.PartitionLeases;
import com.tutorials.outbox.relay.PollingRelay;
import com.tutorials.outbox.relay.PublishObserver;
import com.tutorials.outbox.relay.RelayConfig;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.DbStats;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.support.Backoff;
import com.tutorials.outbox.support.VirtualClock;
import com.tutorials.outbox.support.Zipf;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;

/**
 * The deterministic load simulation behind {@code make load-test} and
 * {@code golden/load_test.json}.
 *
 * <p>A discrete-event loop on a {@link VirtualClock} drives the real classes (order service,
 * database, outbox, polling relays with partition leases, the log-tailing relay, broker,
 * inbox consumer). Writes arrive as a Poisson process on Zipf-skewed orders. Time is spent
 * only by a cost model (a claim query costs a base plus a little per row scanned, a publish
 * a broker round trip plus a little per message, and so on), so every number is the same
 * on every machine. Each relay is a single-threaded actor: claim, then publish, then
 * complete, one partition after the other, then it sleeps for the polling interval.
 *
 * <p>Faults (the "+ faults" configurations): a relay crashes between publishing and marking
 * rows sent, another stalls in a long GC pause (longer than its leases) and wakes up as a
 * zombie, the broker is down for a second, every 997th acknowledgement is lost, some
 * payloads are too large (poison), and the consumer sees reordered and redelivered batches.
 *
 * @author Animesh Kumar Dubey
 */
public final class OutboxSimulation {

    /**
     * The modelled workload and costs (milliseconds).
     *
     * @param ratePerSec      write transactions per second (each writes one event)
     * @param durationMs      how long writes arrive
     * @param aggregates      distinct orders
     * @param zipfS           skew of order popularity
     * @param partitions      outbox and broker partitions
     * @param batchSize       rows per claim
     * @param rowLeaseMs      claim lease
     * @param partitionLeaseMs partition ownership lease
     * @param heartbeatMs     relay heartbeat interval
     * @param retentionMs     sent rows are kept this long
     * @param claimBaseMs     cost of one claim query
     * @param perRowScannedMs extra cost per row a claim visits
     * @param publishBaseMs   one broker round trip (acks=all)
     * @param perMessageMs    extra cost per message in a publish
     * @param completeBaseMs  cost of the mark-sent transaction
     * @param perRowWrittenMs extra cost per row updated
     * @param cdcTailMs       how often the log reader looks for new records when idle
     * @param perLogRecordMs  cost per log record read
     * @param consumerPollMs  consumer poll interval
     * @param seed            seed for arrivals, keys and jitter
     */
    public record Workload(double ratePerSec, long durationMs, int aggregates, double zipfS, int partitions,
                           int batchSize, long rowLeaseMs, long partitionLeaseMs, long heartbeatMs, long retentionMs,
                           double claimBaseMs, double perRowScannedMs, double publishBaseMs, double perMessageMs,
                           double completeBaseMs, double perRowWrittenMs, long cdcTailMs, double perLogRecordMs,
                           long consumerPollMs, long seed) {

        /** @return 3,000 writes/s for 10 s over 20,000 orders (Zipf 1.1), 16 partitions */
        public static Workload standard() {
            return new Workload(3_000, 10_000, 20_000, 1.1, 16, 200, 1_000, 2_000, 500, 2_000,
                    0.5, 0.002, 4.0, 0.05, 0.5, 0.2, 10, 0.001, 10, 7);
        }
    }

    /**
     * One configuration.
     *
     * @param name       table label
     * @param cdc        log tailing instead of polling
     * @param relays     polling relays
     * @param intervalMs polling interval
     * @param faults     inject the fault schedule
     */
    public record Config(String name, boolean cdc, int relays, long intervalMs, boolean faults) {
    }

    /**
     * Results of one configuration.
     *
     * @param config                configuration label
     * @param events                events committed
     * @param writesRefused         writes refused by back-pressure
     * @param throughputPerSec      events published per second (first publish of each)
     * @param p50Ms                 publish lag (commit to first acknowledged publish)
     * @param p95Ms                 95th percentile
     * @param p99Ms                 99th percentile
     * @param maxMs                 worst
     * @param peakBacklog           most events committed but not yet published
     * @param duplicatesPublished   messages the broker stored more than once
     * @param duplicatesApplied     effects applied twice by the inbox consumer (must be 0)
     * @param naiveDuplicateApplies what a consumer without an inbox would have applied twice
     * @param lostEvents            committed events never handled downstream (must be 0)
     * @param outOfOrder            effects applied out of order per key (must be 0)
     * @param parked                deliveries that arrived early and waited for a predecessor
     * @param deadLettered          events moved to the dead letter table
     * @param fencedRows            mark-sent refused because another relay owned the claim
     * @param pollQueriesPerSec     claim and mark-sent transactions per second (polling load)
     * @param rowsScannedPerSec     rows visited by claim and cleanup scans per second
     * @param logRecordsReadPerSec  log records read per second (log tailing)
     * @param hottestPartitionShare share of events in the busiest partition
     */
    public record Result(String config, long events, long writesRefused, double throughputPerSec, double p50Ms,
                         double p95Ms, double p99Ms, double maxMs, long peakBacklog, long duplicatesPublished,
                         long duplicatesApplied, long naiveDuplicateApplies, long lostEvents, long outOfOrder,
                         long parked, long deadLettered, long fencedRows, double pollQueriesPerSec,
                         double rowsScannedPerSec, double logRecordsReadPerSec, double hottestPartitionShare) {
    }

    /** @return the configurations of the load-test table */
    public static List<Config> configs() {
        return List.of(
                new Config("polling, 1 relay, 100 ms", false, 1, 100, false),
                new Config("polling, 4 relays, 100 ms", false, 4, 100, false),
                new Config("polling, 8 relays, 100 ms", false, 8, 100, false),
                new Config("polling, 4 relays, 20 ms", false, 4, 20, false),
                new Config("log tailing (CDC)", true, 1, 0, false),
                new Config("polling, 4 relays + faults", false, 4, 100, true),
                new Config("log tailing (CDC) + faults", true, 1, 0, true));
    }

    /** @return every configuration's result with the standard workload */
    public static List<Result> runAll() {
        List<Result> out = new ArrayList<>();
        for (Config c : configs()) {
            out.add(run(Workload.standard(), c));
        }
        return out;
    }

    // ------------------------------------------------------------------ event loop

    private record Event(long timeMicros, long seq, Runnable action) {
    }

    private final Workload w;
    private final Config cfg;
    private final VirtualClock clock = new VirtualClock(0);
    private final PriorityQueue<Event> queue = new PriorityQueue<>((a, b) -> a.timeMicros != b.timeMicros
            ? Long.compare(a.timeMicros, b.timeMicros) : Long.compare(a.seq, b.seq));
    private long seq;
    private long nowMicros;
    private final Database db;
    private final Outbox outbox;
    private final OrderService orders;
    private final MessageBroker broker;
    private final InboxConsumer consumer;
    private final List<String> committed = new ArrayList<>();
    private final Map<String, Long> createdAt = new HashMap<>();
    private final Set<String> firstPublished = new HashSet<>();
    private final List<Long> lagsMs = new ArrayList<>();
    private final Map<String, Long> versions = new HashMap<>();
    private final int[] perPartition;
    private final List<PollingRelay> relays = new ArrayList<>();
    private long lastFirstPublishMs;
    private long writesRefused;
    private long peakBacklog;
    private long pollTransactions;
    private long logRecordsRead;
    private boolean writing = true;

    private OutboxSimulation(Workload w, Config cfg) {
        this.w = w;
        this.cfg = cfg;
        this.db = new Database(clock);
        this.outbox = new Outbox(db, w.partitions(), cfg.cdc() ? Outbox.Mode.CDC : Outbox.Mode.POLLING);
        this.orders = new OrderService(db, outbox, new BackPressure(60_000, 40_000));
        this.broker = new MessageBroker(clock, w.partitions());
        this.consumer = new InboxConsumer("shipping", clock, 3);
        this.perPartition = new int[w.partitions()];
        if (cfg.faults()) {
            broker.loseAckEvery(997);
            broker.setMaxPayloadBytes(2_000);
            consumer.reorderDeliveries(4, w.seed() + 5);
            consumer.redeliverEvery(50);
        }
    }

    private void at(double ms, Runnable action) {
        long t = Math.max(nowMicros, Math.round(ms * 1000));
        queue.add(new Event(t, seq++, action));
    }

    private double now() {
        return nowMicros / 1000.0;
    }

    private final PublishObserver observer = m -> {
        if (firstPublished.add(m.eventId())) {
            lagsMs.add(m.publishedAtMs() - m.createdAtMs());
            lastFirstPublishMs = Math.max(lastFirstPublishMs, m.publishedAtMs());
        }
    };

    /**
     * Runs one configuration.
     *
     * @param w   the workload
     * @param cfg the configuration
     * @return its result
     */
    public static Result run(Workload w, Config cfg) {
        return new OutboxSimulation(w, cfg).execute();
    }

    private Result execute() {
        scheduleWrites();
        if (cfg.cdc()) {
            startCdc();
        } else {
            startPolling();
        }
        scheduleConsumer();
        scheduleHousekeeping();
        if (cfg.faults()) {
            at(7_000, () -> broker.setDown(true));
            at(8_000, () -> broker.setDown(false));
        }
        long limitMicros = (w.durationMs() + 30_000) * 1000;
        while (!queue.isEmpty()) {
            Event e = queue.poll();
            if (e.timeMicros > limitMicros) {
                break;
            }
            nowMicros = e.timeMicros;
            clock.set(nowMicros / 1000);
            e.action.run();
            if (!writing && consumer.handledCount() >= committed.size()) {
                break;
            }
        }
        return result();
    }

    // ------------------------------------------------------------------ writes

    private void scheduleWrites() {
        Random arrivals = new Random(w.seed());
        Zipf zipf = new Zipf(w.aggregates(), w.zipfS(), new Random(w.seed() + 1));
        double t = 0;
        int n = 0;
        while (true) {
            t += -Math.log(1 - arrivals.nextDouble()) * 1000 / w.ratePerSec();
            if (t >= w.durationMs()) {
                break;
            }
            boolean poison = cfg.faults() && ++n % 5_000 == 0;
            // A poison write is a new order whose customer id is too large for the broker.
            String id = poison ? "poison-" + n : "o-" + zipf.next();
            at(t, () -> write(id, poison));
        }
        at(w.durationMs(), () -> writing = false);
    }

    private void write(String orderId, boolean poison) {
        try {
            OrderResult r;
            Long v = versions.get(orderId);
            if (v == null) {
                r = orders.create(orderId, poison ? "c-" + "x".repeat(3_000) : "c-1", 1_000);
            } else {
                r = orders.amend(orderId, 1_000 + v);
            }
            versions.put(orderId, r.order().version());
            committed.add(r.event().eventId());
            createdAt.put(r.event().eventId(), r.event().createdAtMs());
            perPartition[r.event().partition()]++;
        } catch (BackPressureException e) {
            writesRefused++;
        }
    }

    // ------------------------------------------------------------------ polling relays

    private final class RelayActor {
        final PollingRelay relay;
        List<Integer> owned = List.of();
        double nextHeartbeat;
        double stalledUntil;
        boolean dead;

        RelayActor(PollingRelay relay) {
            this.relay = relay;
        }

        /** Runs an action now, or when a GC pause ends. */
        void act(double t, Runnable action) {
            at(Math.max(t, stalledUntil), () -> {
                if (dead) {
                    return;
                }
                if (now() < stalledUntil) {
                    act(stalledUntil, action);
                    return;
                }
                try {
                    action.run();
                } catch (SimulatedCrashException e) {
                    dead = true;
                }
            });
        }
    }

    private void startPolling() {
        PartitionLeases leases = new PartitionLeases(db, w.partitions(), w.partitionLeaseMs(), w.partitionLeaseMs());
        RelayConfig rc = new RelayConfig(w.batchSize(), w.rowLeaseMs(), new Backoff(50, 1_000));
        List<RelayActor> actors = new ArrayList<>();
        for (int i = 1; i <= cfg.relays(); i++) {
            RelayActor a = new RelayActor(new PollingRelay("relay-" + i, outbox, broker, rc, w.seed() + 100 + i,
                    observer));
            leases.join(a.relay.id());
            actors.add(a);
            relays.add(a.relay);
        }
        for (int i = 0; i < actors.size(); i++) {
            RelayActor a = actors.get(i);
            a.act(i * 0.1, () -> cycle(a, leases));
        }
        if (cfg.faults() && actors.size() >= 3) {
            at(3_000, () -> actors.get(1).relay.crashAfterNextPublish());
            at(6_000, () -> actors.get(2).stalledUntil = 6_000 + 2_500);
        }
    }

    private void cycle(RelayActor a, PartitionLeases leases) {
        double t = now();
        if (t >= a.nextHeartbeat) {
            a.owned = leases.heartbeat(a.relay.id());
            a.nextHeartbeat = t + w.heartbeatMs();
            t += 1.0; // one small transaction
        }
        pollNext(a, leases, new ArrayList<>(a.owned), 0, t);
    }

    private void pollNext(RelayActor a, PartitionLeases leases, List<Integer> parts, int index, double t) {
        if (index >= parts.size()) {
            a.act(t + cfg.intervalMs(), () -> cycle(a, leases));
            return;
        }
        a.act(t, () -> {
            PollingRelay.Claim claim = a.relay.claim(parts.get(index));
            if (claim.paused()) {
                pollNext(a, leases, parts, index + 1, now());
                return;
            }
            pollTransactions++;
            double claimCost = w.claimBaseMs() + w.perRowScannedMs() * claim.rowsScanned()
                    + w.perRowWrittenMs() * claim.events().size();
            if (claim.isEmpty()) {
                pollNext(a, leases, parts, index + 1, now() + claimCost);
                return;
            }
            double publishAt = now() + claimCost + w.publishBaseMs() + w.perMessageMs() * claim.events().size();
            a.act(publishAt, () -> {
                PollingRelay.Published pub = a.relay.publish(claim);
                double completeAt = now() + w.completeBaseMs() + w.perRowWrittenMs() * claim.events().size();
                a.act(completeAt, () -> {
                    pollTransactions++;
                    a.relay.complete(pub);
                    pollNext(a, leases, parts, index + 1, now());
                });
            });
        });
    }

    // ------------------------------------------------------------------ log tailing

    private void startCdc() {
        CdcRelay cdc = new CdcRelay("cdc-1", outbox, broker, "outbox_slot", 2_000, observer);
        Backoff backoff = new Backoff(50, 1_000);
        Random jitter = new Random(w.seed() + 200);
        int[] failures = {0};
        boolean[] dead = {false};
        Runnable[] tail = new Runnable[1];
        tail[0] = () -> {
            if (dead[0]) {
                return;
            }
            CdcRelay.Batch batch = cdc.read();
            logRecordsRead += batch.recordsRead();
            double readCost = 0.2 + w.perLogRecordMs() * batch.recordsRead();
            if (batch.events().isEmpty()) {
                if (batch.endLsn() > cdc.position()) {
                    cdc.storePosition(new CdcRelay.Published(0, 0, batch.endLsn(), null));
                }
                at(now() + readCost + w.cdcTailMs(), tail[0]);
                return;
            }
            double publishAt = now() + readCost + w.publishBaseMs() + w.perMessageMs() * batch.events().size();
            at(publishAt, () -> {
                CdcRelay.Published pub = cdc.publish(batch);
                at(now() + w.completeBaseMs(), () -> {
                    try {
                        cdc.storePosition(pub);
                    } catch (SimulatedCrashException e) {
                        dead[0] = true;
                        return;
                    }
                    if (pub.failure() != null) {
                        failures[0]++;
                        at(now() + backoff.delayMs(failures[0], jitter), tail[0]);
                    } else {
                        failures[0] = 0;
                        at(now(), tail[0]);
                    }
                });
            });
        };
        at(0, tail[0]);
        if (cfg.faults()) {
            at(3_000, cdc::crashAfterNextPublish);
            at(4_000, () -> {
                // the connector framework restarts the task; it resumes from the stored slot position
                if (dead[0]) {
                    cdc.restart();
                    dead[0] = false;
                    at(now(), tail[0]);
                }
            });
        }
    }

    // ------------------------------------------------------------------ consumer and housekeeping

    private void scheduleConsumer() {
        Runnable[] poll = new Runnable[1];
        poll[0] = () -> {
            for (int p = 0; p < broker.partitions(); p++) {
                consumer.poll(broker, p, 1_000);
            }
            at(now() + w.consumerPollMs(), poll[0]);
        };
        at(w.consumerPollMs(), poll[0]);
    }

    private void scheduleHousekeeping() {
        Runnable[] job = new Runnable[1];
        job[0] = () -> {
            outbox.cleanup(clock.millis(), w.retentionMs(), 1_000_000);
            db.checkpoint();
            at(now() + 1_000, job[0]);
        };
        at(1_000, job[0]);
        Runnable[] sample = new Runnable[1];
        sample[0] = () -> {
            peakBacklog = Math.max(peakBacklog, committed.size() - firstPublished.size());
            at(now() + 50, sample[0]);
        };
        at(50, sample[0]);
    }

    // ------------------------------------------------------------------ results

    private Result result() {
        long[] lags = lagsMs.stream().mapToLong(Long::longValue).toArray();
        Arrays.sort(lags);
        Set<String> handled = consumer.handledEventIds();
        long lost = committed.stream().filter(id -> !handled.contains(id)).count();
        NaiveConsumer naive = new NaiveConsumer();
        naive.drain(broker);
        DbStats stats = db.stats();
        double seconds = Math.max(1, lastFirstPublishMs) / 1000.0;
        long fenced = 0;
        for (PollingRelay r : relays) {
            fenced += (Long) r.stats().get("fencedRows");
        }
        int max = Arrays.stream(perPartition).max().orElse(0);
        return new Result(cfg.name(), committed.size(), writesRefused, round(committed.size() / seconds, 1),
                pct(lags, 0.50), pct(lags, 0.95), pct(lags, 0.99), lags.length == 0 ? 0 : lags[lags.length - 1],
                peakBacklog, broker.duplicates(), consumer.duplicateApplies(), naive.duplicateApplies(), lost,
                consumer.outOfOrderApplies(), consumer.parkedCount(), outbox.deadLetteredCount(),
                fenced, round(pollTransactions / seconds, 1), round(stats.rowsScanned() / seconds, 1),
                round(logRecordsRead / seconds, 1), round(max / (double) Math.max(1, committed.size()), 3));
    }

    private static double pct(long[] sorted, double q) {
        if (sorted.length == 0) {
            return 0;
        }
        int rank = (int) Math.ceil(q * sorted.length);
        return sorted[Math.max(rank, 1) - 1];
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }

    /**
     * The workload and results as plain maps, for the golden file.
     *
     * @param results from {@link #runAll}
     * @return a JSON-ready tree
     */
    public static Map<String, Object> toGolden(List<Result> results) {
        Workload w = Workload.standard();
        Map<String, Object> workload = new LinkedHashMap<>();
        workload.put("ratePerSec", w.ratePerSec());
        workload.put("durationMs", w.durationMs());
        workload.put("aggregates", w.aggregates());
        workload.put("zipfS", w.zipfS());
        workload.put("partitions", w.partitions());
        workload.put("batchSize", w.batchSize());
        workload.put("rowLeaseMs", w.rowLeaseMs());
        workload.put("partitionLeaseMs", w.partitionLeaseMs());
        workload.put("retentionMs", w.retentionMs());
        workload.put("publishBaseMs", w.publishBaseMs());
        List<Object> rows = new ArrayList<>();
        for (Result r : results) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("config", r.config());
            m.put("events", r.events());
            m.put("writesRefused", r.writesRefused());
            m.put("throughputPerSec", r.throughputPerSec());
            m.put("p50Ms", r.p50Ms());
            m.put("p95Ms", r.p95Ms());
            m.put("p99Ms", r.p99Ms());
            m.put("maxMs", r.maxMs());
            m.put("peakBacklog", r.peakBacklog());
            m.put("duplicatesPublished", r.duplicatesPublished());
            m.put("duplicatesApplied", r.duplicatesApplied());
            m.put("naiveDuplicateApplies", r.naiveDuplicateApplies());
            m.put("lostEvents", r.lostEvents());
            m.put("outOfOrder", r.outOfOrder());
            m.put("parked", r.parked());
            m.put("deadLettered", r.deadLettered());
            m.put("fencedRows", r.fencedRows());
            m.put("pollQueriesPerSec", r.pollQueriesPerSec());
            m.put("rowsScannedPerSec", r.rowsScannedPerSec());
            m.put("logRecordsReadPerSec", r.logRecordsReadPerSec());
            m.put("hottestPartitionShare", r.hottestPartitionShare());
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workload", workload);
        out.put("results", rows);
        return out;
    }
}
