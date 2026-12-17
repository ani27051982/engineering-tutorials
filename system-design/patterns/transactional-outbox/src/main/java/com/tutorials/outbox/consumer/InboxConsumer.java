package com.tutorials.outbox.consumer;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.Transaction;
import com.tutorials.outbox.support.TimeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * A downstream service that turns at-least-once, possibly reordered delivery into an
 * exactly-once, in-order effect. It has its own database; for every message, in ONE
 * transaction there:
 *
 * <ol>
 *   <li><b>Inbox check</b>: if the event id is already in the {@code inbox} table, it was
 *       applied before: skip it (a duplicate from a relay retry or a redelivery).</li>
 *   <li><b>Sequence check</b>: per aggregate it stores the last applied sequence number. A
 *       sequence at or below it is a late duplicate (also caught after the inbox row was
 *       cleaned up). A sequence above the next expected one arrived early: it is parked in
 *       the {@code parked} table (durably, so a crash does not lose it) until the gap fills.</li>
 *   <li><b>Apply</b>: the effect (here an {@code order_view} row), the inbox row and the new
 *       position commit together, so the effect can never be applied without being
 *       recorded, or recorded without being applied.</li>
 * </ol>
 * A message whose handler keeps failing is moved to {@code consumer_dlq} after
 * {@code maxAttempts}, and its sequence number is treated as handled so the aggregate is not
 * blocked forever. A {@code DeadLettered} marker from the relay advances the sequence the
 * same way.
 *
 * <p>Fault hooks for tests and the simulation: {@link #reorderDeliveries} shuffles each
 * fetched batch, {@link #redeliverEvery} replays a batch as if the consumer crashed before
 * committing its broker offset.
 *
 * @author Animesh Kumar Dubey
 */
public final class InboxConsumer {

    /** Inbox table: event id to the time it was applied. */
    public static final String INBOX = "inbox";
    /** Last applied sequence per aggregate. */
    public static final String POSITIONS = "aggregate_positions";
    /** Messages that arrived before their predecessor. */
    public static final String PARKED = "parked";
    /** The effect: one row per order. */
    public static final String VIEW = "order_view";
    /** Messages the handler could not process. */
    public static final String DLQ = "consumer_dlq";

    /** What happened to one message. */
    public enum Outcome {
        /** Applied now (and maybe parked successors after it). */
        APPLIED,
        /** Already applied: skipped. */
        DUPLICATE,
        /** Arrived early: parked until its predecessor arrives. */
        PARKED,
        /** The handler failed; it will be delivered again. */
        FAILED,
        /** The handler failed too often: moved to the consumer DLQ. */
        DEAD_LETTERED
    }

    /** The effect of one message, applied inside the consumer's transaction. */
    @FunctionalInterface
    public interface Handler {

        /**
         * Applies a message.
         *
         * @param tx the consumer's transaction
         * @param m  the message
         * @throws Exception to refuse it (it is retried, then dead-lettered)
         */
        void apply(Transaction tx, Message m) throws Exception;
    }

    /**
     * One applied effect, kept to prove the guarantees (duplicates applied, order).
     *
     * @param aggregateId aggregate
     * @param seq         sequence number
     * @param eventId     event id
     */
    public record Applied(String aggregateId, long seq, String eventId) {
    }

    private final String name;
    private final Database db;
    private final Handler handler;
    private final int maxAttempts;
    private final Map<Integer, Long> offsets = new HashMap<>();
    private final Map<String, Integer> attempts = new HashMap<>();
    private final List<Applied> appliedLog = new ArrayList<>();
    private final Map<String, Long> lastAppliedSeq = new HashMap<>();
    private Random reorderRandom;
    private int reorderWindow;
    private long redeliverEvery;
    private long batchesWithMessages;
    private long received;
    private long applied;
    private long duplicates;
    private long parked;
    private long markers;
    private long deadLettered;
    private long redeliveries;
    private long duplicateApplies;
    private long outOfOrderApplies;

    /**
     * Creates a consumer with the default effect (upsert {@code order_view}).
     *
     * @param name        consumer name
     * @param clock       time source of its own database
     * @param maxAttempts handler attempts before the consumer DLQ
     */
    public InboxConsumer(String name, TimeSource clock, int maxAttempts) {
        this(name, clock, maxAttempts, InboxConsumer::upsertView);
    }

    /**
     * Creates a consumer.
     *
     * @param name        consumer name
     * @param clock       time source of its own database
     * @param maxAttempts handler attempts before the consumer DLQ
     * @param handler     the effect
     */
    public InboxConsumer(String name, TimeSource clock, int maxAttempts, Handler handler) {
        this.name = name;
        this.db = new Database(clock);
        this.handler = handler;
        this.maxAttempts = maxAttempts;
    }

    /** The default effect: the latest status of each order. */
    static void upsertView(Transaction tx, Message m) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("orderId", m.aggregateId());
        row.put("lastEvent", m.type());
        row.put("version", m.aggregateSeq());
        tx.put(VIEW, m.aggregateId(), row);
    }

    /** @return the consumer's own database */
    public Database db() {
        return db;
    }

    /** @return the consumer name */
    public String name() {
        return name;
    }

    /**
     * Handles one delivered message.
     *
     * @param m the message
     * @return what happened
     */
    public synchronized Outcome handle(Message m) {
        received++;
        Outcome outcome;
        Transaction tx = db.begin();
        try {
            long last = position(tx, m.aggregateId());
            if (tx.get(INBOX, m.eventId()) != null) {
                duplicates++;
                outcome = Outcome.DUPLICATE;
            } else if (m.aggregateSeq() <= last) {
                duplicates++; // the inbox row was cleaned up, but the sequence still says "done"
                outcome = Outcome.DUPLICATE;
            } else if (m.aggregateSeq() > last + 1) {
                String key = parkKey(m.aggregateId(), m.aggregateSeq());
                if (tx.get(PARKED, key) == null) {
                    tx.put(PARKED, key, m);
                    tx.commit();
                    parked++;
                }
                return Outcome.PARKED;
            } else {
                outcome = applyInTx(tx, m);
                if (outcome == Outcome.FAILED) {
                    return outcome;
                }
            }
        } finally {
            tx.abort();
        }
        // Also after a duplicate: a redelivered predecessor retries a parked successor whose
        // handler failed earlier.
        return drainParked(m.aggregateId()) == Outcome.FAILED ? Outcome.FAILED : outcome;
    }

    private Outcome applyInTx(Transaction tx, Message m) {
        Outcome outcome = Outcome.APPLIED;
        if (OutboxEvent.DEAD_LETTERED.equals(m.type())) {
            markers++;
        } else {
            try {
                handler.apply(tx, m);
            } catch (Exception e) {
                int n = attempts.merge(m.eventId(), 1, Integer::sum);
                if (n < maxAttempts) {
                    return Outcome.FAILED;
                }
                tx.abort();
                tx = db.begin();
                tx.put(DLQ, m.eventId(), Map.of("message", m, "error", String.valueOf(e.getMessage())));
                outcome = Outcome.DEAD_LETTERED;
            }
        }
        tx.put(INBOX, m.eventId(), db.clock().millis());
        tx.put(POSITIONS, m.aggregateId(), m.aggregateSeq());
        tx.delete(PARKED, parkKey(m.aggregateId(), m.aggregateSeq()));
        tx.commit();
        attempts.remove(m.eventId());
        if (outcome == Outcome.DEAD_LETTERED) {
            deadLettered++;
        } else if (!OutboxEvent.DEAD_LETTERED.equals(m.type())) {
            applied++;
        }
        record(m);
        return outcome;
    }

    private void record(Message m) {
        Long prev = lastAppliedSeq.get(m.aggregateId());
        if (prev != null && m.aggregateSeq() <= prev) {
            duplicateApplies++;
        } else if ((prev == null ? 0 : prev) + 1 != m.aggregateSeq()) {
            outOfOrderApplies++;
        }
        lastAppliedSeq.merge(m.aggregateId(), m.aggregateSeq(), Math::max);
        appliedLog.add(new Applied(m.aggregateId(), m.aggregateSeq(), m.eventId()));
    }

    private Outcome drainParked(String aggregateId) {
        while (true) {
            long next = position(null, aggregateId) + 1;
            Message m = (Message) db.get(PARKED, parkKey(aggregateId, next));
            if (m == null) {
                return Outcome.APPLIED;
            }
            Transaction tx = db.begin();
            try {
                if (applyInTx(tx, m) == Outcome.FAILED) {
                    return Outcome.FAILED;
                }
            } finally {
                tx.abort();
            }
        }
    }

    private long position(Transaction tx, String aggregateId) {
        Object v = tx == null ? db.get(POSITIONS, aggregateId) : tx.get(POSITIONS, aggregateId);
        return v == null ? 0 : (Long) v;
    }

    private static String parkKey(String aggregateId, long seq) {
        return aggregateId + "#" + String.format("%012d", seq);
    }

    /**
     * Fetches and handles up to {@code max} messages of one broker partition. The offset
     * is committed only when the whole batch was handled (a failure replays the batch;
     * the inbox skips what was already applied).
     *
     * @param broker    the broker
     * @param partition broker partition
     * @param max       batch size
     * @return messages handled
     */
    public synchronized int poll(MessageBroker broker, int partition, int max) {
        long offset = offsets.getOrDefault(partition, 0L);
        List<Message> batch = new ArrayList<>(broker.fetch(partition, offset, max));
        if (batch.isEmpty()) {
            return 0;
        }
        batchesWithMessages++;
        if (reorderWindow > 1) {
            for (int i = 0; i < batch.size(); i += reorderWindow) {
                Collections.shuffle(batch.subList(i, Math.min(batch.size(), i + reorderWindow)), reorderRandom);
            }
        }
        for (Message m : batch) {
            if (handle(m) == Outcome.FAILED) {
                return 0; // offset not committed: the batch comes again
            }
        }
        if (redeliverEvery > 0 && batchesWithMessages % redeliverEvery == 0) {
            redeliveries++;
            return batch.size(); // "crashed" before committing the offset: same batch next poll
        }
        offsets.put(partition, offset + batch.size());
        return batch.size();
    }

    /**
     * Polls every partition until nothing is left (or {@code rounds} rounds).
     *
     * @param broker the broker
     * @param rounds safety limit
     * @return messages handled
     */
    public int drain(MessageBroker broker, int rounds) {
        int total = 0;
        for (int r = 0; r < rounds; r++) {
            int n = 0;
            for (int p = 0; p < broker.partitions(); p++) {
                n += poll(broker, p, 500);
            }
            total += n;
            if (n == 0) {
                break;
            }
        }
        return total;
    }

    /**
     * Shuffles every fetched batch in windows (a delivery-order fault).
     *
     * @param window messages per shuffled window (1 = off)
     * @param seed   shuffle seed
     */
    public synchronized void reorderDeliveries(int window, long seed) {
        this.reorderWindow = window;
        this.reorderRandom = new Random(seed);
    }

    /** @param every replay every n-th non-empty batch (0 = off) */
    public synchronized void redeliverEvery(long every) {
        this.redeliverEvery = every;
    }

    /**
     * Deletes inbox rows older than the retention period (the sequence check keeps catching
     * very late duplicates afterwards).
     *
     * @param now         the current time
     * @param retentionMs keep inbox rows this long
     * @return rows deleted
     */
    public synchronized int cleanupInbox(long now, long retentionMs) {
        Transaction tx = db.begin();
        List<String> old = new ArrayList<>();
        tx.scan(INBOX, "", "\uffff", (k, v, locked) -> {
            if ((Long) v <= now - retentionMs) {
                old.add(k);
            }
            return true;
        });
        old.forEach(k -> tx.delete(INBOX, k));
        tx.commit();
        return old.size();
    }

    /** @return effects applied (dead letters and markers excluded) */
    public synchronized long applied() {
        return applied;
    }

    /** @return duplicates skipped by the inbox or the sequence check */
    public synchronized long duplicatesSkipped() {
        return duplicates;
    }

    /** @return effects applied twice for the same (aggregate, sequence): must stay 0 */
    public synchronized long duplicateApplies() {
        return duplicateApplies;
    }

    /** @return effects applied with a gap or backwards: must stay 0 */
    public synchronized long outOfOrderApplies() {
        return outOfOrderApplies;
    }

    /** @return messages parked because they arrived early */
    public synchronized long parkedCount() {
        return parked;
    }

    /** @return messages parked right now (waiting for a predecessor) */
    public synchronized int parkedNow() {
        return db.count(PARKED, "", "\uffff");
    }

    /** @return {@code DeadLettered} markers handled */
    public synchronized long markers() {
        return markers;
    }

    /** @return messages moved to the consumer DLQ */
    public synchronized long deadLettered() {
        return deadLettered;
    }

    /** @return messages handled once each: applied, markers and dead letters */
    public synchronized int handledCount() {
        return appliedLog.size();
    }

    /** @return every applied effect in order */
    public synchronized List<Applied> appliedLog() {
        return List.copyOf(appliedLog);
    }

    /** @return the set of event ids applied, dead-lettered or skipped as markers */
    public synchronized java.util.Set<String> handledEventIds() {
        java.util.Set<String> out = new java.util.HashSet<>();
        appliedLog.forEach(a -> out.add(a.eventId()));
        return out;
    }

    /** @return counters for {@code /outbox/stats} */
    public synchronized Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("consumer", name);
        m.put("received", received);
        m.put("applied", applied);
        m.put("duplicatesSkipped", duplicates);
        m.put("parked", parked);
        m.put("parkedNow", parkedNow());
        m.put("markers", markers);
        m.put("deadLettered", deadLettered);
        m.put("redeliveries", redeliveries);
        m.put("duplicateApplies", duplicateApplies);
        m.put("outOfOrderApplies", outOfOrderApplies);
        return m;
    }
}
