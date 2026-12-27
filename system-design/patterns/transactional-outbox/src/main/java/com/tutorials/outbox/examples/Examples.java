package com.tutorials.outbox.examples;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.broker.PublishException;
import com.tutorials.outbox.consumer.InboxConsumer;
import com.tutorials.outbox.consumer.NaiveConsumer;
import com.tutorials.outbox.http.Json;
import com.tutorials.outbox.order.BackPressure;
import com.tutorials.outbox.order.BackPressureException;
import com.tutorials.outbox.order.DualWriteOrderService;
import com.tutorials.outbox.order.OrderService;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.relay.CdcRelay;
import com.tutorials.outbox.relay.PartitionLeases;
import com.tutorials.outbox.relay.PollingRelay;
import com.tutorials.outbox.relay.PublishObserver;
import com.tutorials.outbox.relay.RelayConfig;
import com.tutorials.outbox.store.CrashPoint;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.store.Transaction;
import com.tutorials.outbox.store.WalRecord;
import com.tutorials.outbox.support.Backoff;
import com.tutorials.outbox.support.VirtualClock;
import com.tutorials.outbox.support.Zipf;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

/**
 * The five worked examples. Each returns plain maps and lists, so the same output is
 * printed by {@code make examples} / {@code make run-all} and compared with
 * {@code tests/regression/golden/<name>.json} by the regression tests. Everything runs on
 * a {@link VirtualClock} with fixed seeds: same output on every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class Examples {

    private Examples() {
    }

    /** @return example name to its scenario, in README order */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> m = new LinkedHashMap<>();
        m.put("dual_write", Examples::dualWrite);
        m.put("polling_relays", Examples::pollingRelays);
        m.put("log_tailing", Examples::logTailing);
        m.put("partitions_and_cleanup", Examples::partitionsAndCleanup);
        m.put("failures", Examples::failures);
        return m;
    }

    /**
     * Prints every example as JSON.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        for (Map.Entry<String, Supplier<Object>> e : all().entrySet()) {
            System.out.println("== " + e.getKey());
            System.out.println(Json.write(e.getValue().get()));
        }
    }

    /** A database, a one-partition-or-more outbox, an order service, a broker. */
    static final class World {
        final VirtualClock clock = new VirtualClock(1_000);
        final Database db = new Database(clock);
        final Outbox outbox;
        final OrderService orders;
        final MessageBroker broker;

        World(int partitions, Outbox.Mode mode, BackPressure bp) {
            outbox = new Outbox(db, partitions, mode);
            orders = new OrderService(db, outbox, bp);
            broker = new MessageBroker(clock, Math.max(1, partitions));
        }

        World(int partitions) {
            this(partitions, Outbox.Mode.POLLING, BackPressure.off());
        }

        PollingRelay relay(String id, RelayConfig config, long seed) {
            return new PollingRelay(id, outbox, broker, config, seed, PublishObserver.NONE);
        }

        List<String> brokerLog(String aggregateId) {
            List<String> out = new ArrayList<>();
            for (int p = 0; p < broker.partitions(); p++) {
                for (Message m : broker.fetch(p, 0, Integer.MAX_VALUE)) {
                    if (aggregateId == null || m.aggregateId().equals(aggregateId)) {
                        out.add(m.eventId() + " " + m.aggregateId() + "#" + m.aggregateSeq() + " by " + m.publishedBy());
                    }
                }
            }
            return out;
        }
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static List<String> wal(Database db, long fromLsn) {
        List<String> out = new ArrayList<>();
        for (WalRecord r : db.wal().readFrom(fromLsn, Integer.MAX_VALUE)) {
            if (r.kind() == WalRecord.Kind.SEQUENCE) {
                out.add(r.lsn() + " SEQUENCE " + r.table() + "=" + r.value());
            } else if (r.kind() == WalRecord.Kind.COMMIT) {
                out.add(r.lsn() + " tx" + r.txId() + " COMMIT");
            } else {
                out.add(r.lsn() + " tx" + r.txId() + " " + r.kind() + " " + r.table() + "/" + r.key());
            }
        }
        return out;
    }

    private static List<String> claimView(PollingRelay.Claim c) {
        List<String> out = new ArrayList<>();
        for (OutboxEvent e : c.events()) {
            out.add(e.eventId() + " " + e.aggregateId() + "#" + e.aggregateSeq());
        }
        return out;
    }

    // ------------------------------------------------------------------ 1

    /** Example 1: the dual-write problem, then the outbox under the same two crashes. */
    static Object dualWrite() {
        Map<String, Object> out = new LinkedHashMap<>();

        // 1a. commit, then crash before publishing: a lost event
        World a = new World(1);
        DualWriteOrderService dual = new DualWriteOrderService(a.db, a.broker);
        dual.crashBetweenWrites();
        String outcome;
        try {
            dual.createCommitThenPublish("o-1", "c-1", 1250);
            outcome = "no crash";
        } catch (SimulatedCrashException | PublishException e) {
            outcome = e.getMessage();
        }
        out.put("dualWriteCommitThenPublish", map("crash", outcome, "orderInDatabase", a.orders.get("o-1") != null,
                "messagesOnBroker", a.broker.accepted(), "anomaly", "lost event: the order exists, nobody hears of it"));

        // 1b. publish, then the commit fails: a phantom event
        World b = new World(1);
        DualWriteOrderService dual2 = new DualWriteOrderService(b.db, b.broker);
        dual2.crashBetweenWrites();
        try {
            dual2.createPublishThenCommit("o-1", "c-1", 1250);
            outcome = "no crash";
        } catch (SimulatedCrashException | PublishException e) {
            outcome = e.getMessage();
        }
        b.db.recover();
        out.put("dualWritePublishThenCommit", map("crash", outcome, "orderInDatabase", b.orders.get("o-1") != null,
                "messagesOnBroker", b.broker.accepted(), "anomaly", "phantom event: consumers ship an order that does not exist"));

        // 1c. the outbox, crash before the COMMIT record: neither row survives
        World c = new World(1);
        c.db.crashOnNextCommit(CrashPoint.AFTER_CHANGES_BEFORE_COMMIT_RECORD);
        try {
            c.orders.create("o-1", "c-1", 1250);
            outcome = "no crash";
        } catch (SimulatedCrashException e) {
            outcome = e.getMessage();
        }
        List<String> logAtCrash = wal(c.db, 1);
        int replayed = c.db.recover();
        PollingRelay rc = c.relay("relay-1", RelayConfig.defaults(), 1);
        rc.pollOnce(0);
        out.put("outboxCrashBeforeCommitRecord", map("crash", outcome, "log", logAtCrash,
                "transactionsReplayed", replayed, "orderInDatabase", c.orders.get("o-1") != null,
                "outboxRows", c.outbox.stats(c.clock.millis()).rowsPerPartition().get(0),
                "messagesOnBroker", c.broker.accepted(), "result", "neither the order nor its event"));

        // 1d. the outbox, crash after the COMMIT record: both rows survive, the relay publishes
        World d = new World(1);
        d.db.crashOnNextCommit(CrashPoint.AFTER_COMMIT_RECORD_BEFORE_APPLY);
        try {
            d.orders.create("o-1", "c-1", 1250);
            outcome = "no crash";
        } catch (SimulatedCrashException e) {
            outcome = e.getMessage();
        }
        List<String> logD = wal(d.db, 1);
        replayed = d.db.recover();
        d.clock.advance(40);
        PollingRelay rd = d.relay("relay-1", RelayConfig.defaults(), 1);
        int sent = rd.pollOnce(0).markedSent();
        InboxConsumer consumer = new InboxConsumer("shipping", d.clock, 3);
        consumer.drain(d.broker, 4);
        out.put("outboxCrashAfterCommitRecord", map("crash", outcome, "log", logD, "transactionsReplayed", replayed,
                "orderInDatabase", d.orders.get("o-1") != null, "relayMarkedSent", sent,
                "messagesOnBroker", d.broker.accepted(), "consumerApplied", consumer.applied(),
                "result", "both the order and its event"));
        return out;
    }

    // ------------------------------------------------------------------ 2

    /** Example 2: three polling relays on one partition: SKIP LOCKED, leases, a crash, the inbox. */
    static Object pollingRelays() {
        World w = new World(1);
        List<Object> steps = new ArrayList<>();
        w.orders.create("o-1", "c-1", 1250);
        w.orders.create("o-2", "c-2", 800);
        w.orders.changeStatus("o-1", "PAID");
        w.orders.create("o-3", "c-3", 4100);
        w.orders.changeStatus("o-1", "SHIPPED");
        List<String> rows = new ArrayList<>();
        w.db.rows(Outbox.TABLE, Outbox.from(0), Outbox.to(0)).values()
                .forEach(v -> rows.add(((OutboxEvent) v).eventId() + " " + ((OutboxEvent) v).aggregateId() + "#"
                        + ((OutboxEvent) v).aggregateSeq() + " " + ((OutboxEvent) v).type()));
        steps.add(map("step", "five writes, one transaction each", "outbox", rows));

        RelayConfig cfg = new RelayConfig(2, 5_000, new Backoff(50, 5_000));
        PollingRelay a = w.relay("relay-A", cfg, 1);
        PollingRelay b = w.relay("relay-B", cfg, 2);
        PollingRelay c = w.relay("relay-C", cfg, 3);

        PollingRelay.Claim ca = a.claim(0);
        steps.add(map("step", "relay-A claims (batch 2, lease 5 s)", "claimed", claimView(ca)));

        // relay-C's claim query runs while another claim transaction holds evt-4's row lock
        Transaction other = w.db.begin();
        other.tryLock(Outbox.TABLE, Outbox.key(0, 4));
        PollingRelay.Claim cc = c.claim(0);
        other.abort();
        steps.add(map("step", "relay-C claims while an open claim transaction holds evt-4 (SKIP LOCKED)",
                "claimed", claimView(cc), "why", "evt-3 and evt-5 wait behind evt-1 (o-1 is claimed by relay-A); "
                        + "evt-4 is locked, so it is skipped instead of waited for"));

        PollingRelay.Claim cb = b.claim(0);
        steps.add(map("step", "relay-B claims", "claimed", claimView(cb)));

        a.crashAfterNextPublish();
        PollingRelay.Published pa = a.publish(ca);
        String crash;
        try {
            a.complete(pa);
            crash = "none";
        } catch (SimulatedCrashException e) {
            crash = e.getMessage();
        }
        steps.add(map("step", "relay-A publishes, then crashes before marking its rows sent", "crash", crash,
                "broker", w.brokerLog(null)));
        PollingRelay.Completion done = b.complete(b.publish(cb));
        steps.add(map("step", "relay-B publishes and marks sent", "markedSent", done.markedSent()));
        w.clock.advance(1_000);
        PollingRelay.Claim early = c.claim(0);
        steps.add(map("step", "relay-C polls 1 s later", "claimed", claimView(early),
                "why", "evt-1 and evt-2 are still leased by the dead relay-A, so o-1 and o-2 wait"));
        if (!early.isEmpty()) {
            c.complete(c.publish(early));
        }

        w.clock.advance(5_000);
        List<Object> polls = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            PollingRelay.Claim claim = c.claim(0);
            if (claim.isEmpty()) {
                break;
            }
            PollingRelay.Completion comp = c.complete(c.publish(claim));
            polls.add(map("claimed", claimView(claim), "markedSent", comp.markedSent()));
            w.clock.advance(100);
        }
        steps.add(map("step", "5 s later relay-A's leases have expired: relay-C takes over", "polls", polls));

        InboxConsumer inbox = new InboxConsumer("shipping", w.clock, 3);
        inbox.drain(w.broker, 4);
        NaiveConsumer naive = new NaiveConsumer();
        naive.drain(w.broker);
        steps.add(map("step", "consumers read the broker", "broker", w.brokerLog(null),
                "brokerDuplicates", w.broker.duplicates(),
                "inbox", map("applied", inbox.applied(), "duplicatesSkipped", inbox.duplicatesSkipped(),
                        "duplicateApplies", inbox.duplicateApplies(), "outOfOrderApplies", inbox.outOfOrderApplies()),
                "naive", map("applied", naive.applied(), "duplicateApplies", naive.duplicateApplies())));

        // Contrast: plain SKIP LOCKED (no per-aggregate rule) with two relays
        World u = new World(1);
        u.orders.create("o-1", "c-1", 1250);
        u.orders.changeStatus("o-1", "PAID");
        u.orders.changeStatus("o-1", "SHIPPED");
        RelayConfig plain = new RelayConfig(1, 5_000, new Backoff(50, 5_000)).unordered();
        PollingRelay x = u.relay("relay-X", plain, 4);
        PollingRelay y = u.relay("relay-Y", plain, 5);
        PollingRelay.Claim cx = x.claim(0);
        PollingRelay.Claim cy = y.claim(0);
        y.complete(y.publish(cy)); // relay-Y happens to be faster
        x.complete(x.publish(cx));
        PollingRelay.Claim rest = y.claim(0);
        y.complete(y.publish(rest));
        NaiveConsumer naive2 = new NaiveConsumer();
        naive2.drain(u.broker);
        InboxConsumer inbox2 = new InboxConsumer("shipping", u.clock, 3);
        inbox2.drain(u.broker, 4);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("steps", steps);
        out.put("plainSkipLocked", map("relayX", claimView(cx), "relayY", claimView(cy), "broker", u.brokerLog("o-1"),
                "naiveOutOfOrderApplies", naive2.outOfOrderApplies(), "inboxParked", inbox2.parkedCount(),
                "inboxOutOfOrderApplies", inbox2.outOfOrderApplies(),
                "lesson", "without the per-aggregate rule o-1#2 overtook o-1#1; only the inbox's sequence check saved the consumer"));
        return out;
    }

    // ------------------------------------------------------------------ 3

    /** Example 3: log tailing (CDC), the cursor-poller bug it avoids, a crash and a pinned log. */
    static Object logTailing() {
        Map<String, Object> out = new LinkedHashMap<>();
        World w = new World(4, Outbox.Mode.CDC, BackPressure.off());
        CdcRelay cdc = new CdcRelay("cdc-1", w.outbox, w.broker, "outbox_slot", 1_000, PublishObserver.NONE);
        long start = w.db.wal().lastLsn() + 1;
        w.orders.create("o-1", "c-1", 1250);
        w.orders.changeStatus("o-1", "PAID");
        out.put("logOfTwoWrites", wal(w.db, start));
        out.put("outboxRowsInTable", w.outbox.stats(w.clock.millis()).rowsPerPartition().stream()
                .mapToLong(Long::longValue).sum());
        CdcRelay.Batch batch = cdc.read();
        CdcRelay.Published pub = cdc.publish(batch);
        cdc.storePosition(pub);
        out.put("firstStep", map("recordsRead", batch.recordsRead(), "eventsPublished", pub.published(),
                "slotPosition", cdc.position(), "broker", w.brokerLog(null)));

        // a crash between publishing and storing the position
        w.orders.create("o-2", "c-2", 800);
        w.orders.create("o-3", "c-3", 4100);
        w.orders.changeStatus("o-2", "PAID");
        cdc.crashAfterNextPublish();
        String crash;
        try {
            cdc.step();
            crash = "none";
        } catch (SimulatedCrashException e) {
            crash = e.getMessage();
        }
        long before = w.broker.accepted();
        cdc.restart();
        int again = cdc.step();
        InboxConsumer inbox = new InboxConsumer("shipping", w.clock, 3);
        inbox.drain(w.broker, 4);
        out.put("crashBeforeStoringPosition", map("crash", crash, "publishedBeforeCrash", before - 2,
                "republishedAfterRestart", again, "brokerDuplicates", w.broker.duplicates(),
                "consumerApplied", inbox.applied(), "consumerDuplicatesSkipped", inbox.duplicatesSkipped()));

        // the bug a cursor poller has and CDC does not: ids commit out of order
        World p = new World(1);
        Transaction slow = p.db.begin();
        p.outbox.append(slow, "o-1", 1, "OrderCreated", "{}"); // gets id 1 but commits last
        Transaction fast = p.db.begin();
        p.outbox.append(fast, "o-2", 1, "OrderCreated", "{}"); // gets id 2
        fast.commit();
        List<String> cursorSaw = new ArrayList<>();
        long cursor = 0;
        cursor = cursorPoll(p.db, cursor, cursorSaw);
        slow.commit();
        cursor = cursorPoll(p.db, cursor, cursorSaw);
        PollingRelay statusScan = p.relay("relay-1", RelayConfig.defaults(), 1);
        PollingRelay.Claim claim = statusScan.claim(0);
        out.put("cursorPollerBug", map("commitOrder", List.of("evt-2", "evt-1"), "cursorPollerPublished", cursorSaw,
                "cursorAfter", cursor, "statusScanClaims", claimView(claim),
                "lesson", "WHERE id > :cursor skips evt-1 forever (its id was handed out before evt-2's but it "
                        + "committed after); scanning by status, or reading the log in commit order, does not"));

        // a stopped CDC reader pins the log
        World q = new World(4, Outbox.Mode.CDC, BackPressure.off());
        CdcRelay reader = new CdcRelay("cdc-1", q.outbox, q.broker, "outbox_slot", 10_000, PublishObserver.NONE);
        for (int i = 1; i <= 50; i++) {
            q.orders.create("o-" + i, "c-" + i, 100 + i);
        }
        reader.step();
        q.db.checkpoint();
        int afterCatchUp = q.db.wal().size();
        reader.crashAfterNextPublish();
        try {
            reader.step();
        } catch (SimulatedCrashException e) {
            // the reader stays down while 500 more orders are written
        }
        for (int i = 51; i <= 550; i++) {
            q.orders.create("o-" + i, "c-" + i, 100 + i);
        }
        q.db.checkpoint();
        int pinned = q.db.wal().size();
        reader.restart();
        reader.step();
        q.db.checkpoint();
        out.put("slotPinsTheLog", map("walRecordsAfterCheckpointWhileCaughtUp", afterCatchUp,
                "walRecordsAfterCheckpointWithReaderDown", pinned,
                "walRecordsAfterReaderCaughtUp", q.db.wal().size(),
                "lesson", "a stopped reader keeps every log record since its position: alert on slot lag"));
        return out;
    }

    private static long cursorPoll(Database db, long cursor, List<String> published) {
        long c = cursor;
        for (Object v : db.rows(Outbox.TABLE, Outbox.from(0), Outbox.to(0)).values()) {
            OutboxEvent ev = (OutboxEvent) v;
            if (ev.id() > c) {
                published.add(ev.eventId());
                c = ev.id();
            }
        }
        return c;
    }

    // ------------------------------------------------------------------ 4

    /** Example 4: partition ownership, a relay crash and a join, key skew, cleanup. */
    static Object partitionsAndCleanup() {
        Map<String, Object> out = new LinkedHashMap<>();
        World w = new World(16);
        PartitionLeases leases = new PartitionLeases(w.db, 16, 3_000, 3_000);
        List<String> ids = List.of("relay-1", "relay-2", "relay-3");
        ids.forEach(leases::join);
        Map<String, Object> first = new LinkedHashMap<>();
        for (String id : ids) {
            first.put(id, leases.heartbeat(id));
        }
        out.put("threeRelays", first);

        // relay-2 crashes: its leases expire, the survivors take its partitions
        w.clock.advance(1_000);
        leases.heartbeat("relay-1");
        leases.heartbeat("relay-3");
        w.clock.advance(2_500); // relay-2's last heartbeat was 3.5 s ago: lease and membership expired
        Map<String, Object> afterCrash = new LinkedHashMap<>();
        for (String id : List.of("relay-1", "relay-3")) {
            afterCrash.put(id, leases.heartbeat(id));
        }
        Map<String, Object> epochs = new LinkedHashMap<>();
        leases.leases().forEach((p, l) -> {
            if (l.epoch() > 1) {
                epochs.put(String.valueOf(p), l.owner() + " (epoch " + l.epoch() + ")");
            }
        });
        out.put("afterRelay2Crashed", map("owned", afterCrash, "movedPartitions", epochs));

        // relay-4 joins: the others shed their surplus, relay-4 takes it, over a few heartbeats
        leases.join("relay-4");
        List<Object> rounds = new ArrayList<>();
        for (int round = 1; round <= 2; round++) {
            w.clock.advance(1_000);
            Map<String, Object> r = new LinkedHashMap<>();
            for (String id : List.of("relay-1", "relay-3", "relay-4")) {
                r.put(id, leases.heartbeat(id));
            }
            rounds.add(r);
        }
        out.put("relay4Joins", rounds);

        // key skew: 4,000 events over 1,000 orders with Zipf(1.1) popularity
        Zipf zipf = new Zipf(1_000, 1.1, new Random(42));
        Map<String, Long> versions = new LinkedHashMap<>();
        for (int i = 0; i < 4_000; i++) {
            String id = "o-" + zipf.next();
            Long v = versions.get(id);
            if (v == null) {
                w.orders.create(id, "c-1", 500);
                versions.put(id, 1L);
            } else {
                Transaction tx = w.db.begin();
                w.outbox.append(tx, id, v + 1, "OrderUpdated", "{}");
                tx.commit();
                versions.put(id, v + 1);
            }
        }
        List<Long> pending = w.outbox.stats(w.clock.millis()).pendingPerPartition();
        long max = pending.stream().mapToLong(Long::longValue).max().orElse(0);
        String hottest = "o-" + 1;
        out.put("keySkew", map("events", 4_000, "pendingPerPartition", pending,
                "hottestPartitionShare", Math.round(max * 1000.0 / 4_000) / 1000.0, "evenShare", 1.0 / 16,
                "hottestOrder", hottest, "hottestOrderEvents", versions.get(hottest),
                "lesson", "one aggregate's events stay in one partition, so a hot order is a hot partition; "
                        + "more partitions do not split it"));

        // cleanup: sent rows that are not deleted are still scanned by every claim query
        PollingRelay relay = w.relay("relay-1", new RelayConfig(500, 5_000, new Backoff(50, 5_000)), 1);
        List<Integer> all = new ArrayList<>();
        for (int p = 0; p < 16; p++) {
            all.add(p);
        }
        for (int i = 0; i < 20; i++) {
            if (relay.pollAll(all) == 0) {
                break;
            }
        }
        long scannedBefore = w.db.stats().rowsScanned();
        relay.pollAll(all);
        long scanIdleWithSentRows = w.db.stats().rowsScanned() - scannedBefore;
        w.clock.advance(60_000);
        int deleted = w.outbox.cleanup(w.clock.millis(), 60_000, 10_000);
        scannedBefore = w.db.stats().rowsScanned();
        relay.pollAll(all);
        long scanIdleAfterCleanup = w.db.stats().rowsScanned() - scannedBefore;
        out.put("cleanup", map("rowsScannedByOneIdleRoundBeforeCleanup", scanIdleWithSentRows,
                "rowsDeletedByCleanup", deleted, "rowsScannedByOneIdleRoundAfterCleanup", scanIdleAfterCleanup,
                "lesson", "without cleanup every poll pays for every event ever sent; with a 60 s retention the "
                        + "scan stays proportional to the backlog"));
        return out;
    }

    // ------------------------------------------------------------------ 5

    /** The broker outage of example 5a again, with a back-off of 1 ms: over before the next poll. */
    private static long publishCallsRetryingEveryPoll() {
        World w = new World(4, Outbox.Mode.POLLING, new BackPressure(250, 100));
        PollingRelay relay = w.relay("relay-1", new RelayConfig(100, 5_000, new Backoff(1, 1)), 7);
        w.broker.setDown(true);
        for (int i = 1; i <= 300; i++) {
            try {
                w.orders.create("o-" + i, "c-" + i, 100 + i);
            } catch (BackPressureException e) {
                // refused, as in 5a: the outbox is full
            }
            w.clock.advance(10);
            relay.pollAll(List.of(0, 1, 2, 3));
        }
        return w.broker.publishCalls();
    }

    /** Example 5: broker down and back-pressure, lost acks, a poison message, reordered delivery. */
    static Object failures() {
        Map<String, Object> out = new LinkedHashMap<>();

        // 5a. broker down for 3 s: backlog grows, back-pressure refuses writes, jittered retries
        World w = new World(4, Outbox.Mode.POLLING, new BackPressure(250, 100));
        PollingRelay relay = w.relay("relay-1", new RelayConfig(100, 5_000, new Backoff(50, 2_000)), 7);
        List<Integer> all = List.of(0, 1, 2, 3);
        w.broker.setDown(true);
        int accepted = 0;
        int refused = 0;
        long publishFailuresBefore = (Long) relay.stats().get("publishFailures");
        for (int i = 1; i <= 300; i++) {
            try {
                w.orders.create("o-" + i, "c-" + i, 100 + i);
                accepted++;
            } catch (BackPressureException e) {
                refused++;
            }
            w.clock.advance(10);
            relay.pollAll(all);
        }
        long failedWhileDown = (Long) relay.stats().get("publishFailures") - publishFailuresBefore;
        long pendingAtPeak = w.outbox.pendingCount();
        w.broker.setDown(false);
        long recoveredAt = w.clock.millis();
        int rounds = 0;
        while (w.outbox.pendingCount() > 0 && rounds < 200) {
            w.clock.advance(10);
            relay.pollAll(all);
            rounds++;
        }
        boolean acceptsAgain;
        try {
            w.orders.create("o-after", "c-after", 999);
            acceptsAgain = true;
        } catch (BackPressureException e) {
            acceptsAgain = false;
        }
        Backoff backoff = new Backoff(50, 2_000);
        Random jitter = new Random(7);
        List<Long> ceilings = new ArrayList<>();
        List<Long> delays = new ArrayList<>();
        for (int attempt = 1; attempt <= 7; attempt++) {
            ceilings.add(backoff.ceilingMs(attempt));
            delays.add(backoff.delayMs(attempt, jitter));
        }
        out.put("brokerDown", map("writesAccepted", accepted, "writesRefusedByBackPressure", refused,
                "pendingAtPeak", pendingAtPeak, "publishCallsFailedWhileDown", failedWhileDown,
                "publishCallsWithoutBackoffWouldBe", publishCallsRetryingEveryPoll(), "drainedInMs", w.clock.millis() - recoveredAt,
                "acceptsWritesAgain", acceptsAgain, "backoffCeilingsMs", ceilings, "jitteredDelaysMs", delays));

        // 5b. lost acknowledgements: stored, but the relay sees a timeout and publishes again
        World l = new World(2);
        l.broker.loseAckEvery(4);
        PollingRelay r = l.relay("relay-1", new RelayConfig(10, 5_000, new Backoff(20, 1_000)), 3);
        for (int i = 1; i <= 12; i++) {
            l.orders.create("o-" + i, "c-" + i, 100 + i);
        }
        for (int round = 0; round < 50 && l.outbox.pendingCount() > 0; round++) {
            l.clock.advance(100);
            r.pollAll(List.of(0, 1));
        }
        InboxConsumer inboxL = new InboxConsumer("shipping", l.clock, 3);
        inboxL.drain(l.broker, 4);
        out.put("lostAcks", map("events", 12, "brokerAccepted", l.broker.accepted(), "acksLost", l.broker.acksLost(),
                "brokerDuplicates", l.broker.duplicates(), "consumerApplied", inboxL.applied(),
                "consumerDuplicatesSkipped", inboxL.duplicatesSkipped(), "duplicateApplies", inboxL.duplicateApplies()));

        // 5c. a poison message: refused for good, moved to the DLQ, a marker keeps o-2's order
        World p = new World(1);
        p.broker.setMaxPayloadBytes(200);
        p.orders.create("o-1", "c-1", 100);
        p.orders.create("o-2", "c-" + "x".repeat(150), 200); // its payload is too large
        Transaction tx = p.db.begin();
        p.outbox.append(tx, "o-2", 2, "OrderPaid", "{\"orderId\":\"o-2\"}");
        tx.commit();
        p.orders.create("o-3", "c-3", 300);
        PollingRelay pr = p.relay("relay-1", RelayConfig.defaults(), 5);
        PollingRelay.Completion first = pr.pollOnce(0);
        PollingRelay.Completion second = pr.pollOnce(0);
        InboxConsumer inboxP = new InboxConsumer("shipping", p.clock, 3);
        inboxP.drain(p.broker, 4);
        out.put("poisonMessage", map("firstPoll", map("markedSent", first.markedSent(),
                        "deadLettered", first.deadLettered(), "released", first.released()),
                "secondPoll", map("markedSent", second.markedSent()), "broker", p.brokerLog(null),
                "dlqRows", p.outbox.deadLetteredCount(), "consumerApplied", inboxP.applied(),
                "consumerMarkers", inboxP.markers(), "outOfOrderApplies", inboxP.outOfOrderApplies()));

        // 5d. a message the consumer cannot process, and reordered delivery
        World c = new World(1);
        for (int i = 1; i <= 6; i++) {
            c.orders.create("o-" + i, "c-" + i, 100 * i);
            c.orders.changeStatus("o-" + i, "PAID");
            c.orders.changeStatus("o-" + i, "SHIPPED");
        }
        PollingRelay cr = c.relay("relay-1", RelayConfig.defaults(), 9);
        cr.pollOnce(0);
        InboxConsumer picky = new InboxConsumer("shipping", c.clock, 3, (t, m) -> {
            if (m.aggregateId().equals("o-4") && m.type().equals("OrderPaid")) {
                throw new IllegalStateException("cannot parse address of o-4");
            }
            t.put(InboxConsumer.VIEW, m.aggregateId(), m.type());
        });
        picky.reorderDeliveries(4, 11);
        int handled = 0;
        for (int i = 0; i < 10; i++) {
            handled += picky.poll(c.broker, 0, 6);
        }
        NaiveConsumer naive = new NaiveConsumer();
        List<Message> shuffled = new ArrayList<>(c.broker.fetch(0, 0, Integer.MAX_VALUE));
        for (int i = 0; i < shuffled.size(); i += 4) {
            java.util.Collections.shuffle(shuffled.subList(i, Math.min(shuffled.size(), i + 4)), new Random(11));
        }
        shuffled.forEach(naive::handle);
        out.put("consumerSide", map("events", 18, "deliveriesHandled", handled, "applied", picky.applied(),
                "parkedBecauseEarly", picky.parkedCount(), "deadLetteredByConsumer", picky.deadLettered(),
                "duplicatesSkipped", picky.duplicatesSkipped(), "duplicateApplies", picky.duplicateApplies(),
                "outOfOrderApplies", picky.outOfOrderApplies(), "naiveOutOfOrderApplies", naive.outOfOrderApplies()));
        return out;
    }
}
