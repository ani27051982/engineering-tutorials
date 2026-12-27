package com.tutorials.outbox.relay;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.broker.PublishException;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.store.Transaction;
import com.tutorials.outbox.store.WalRecord;
import com.tutorials.outbox.support.Backoff;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * The log-tailing relay (change data capture): instead of querying the outbox table it
 * reads the database's write-ahead log from a stored position, the way Debezium reads a
 * PostgreSQL replication slot or the MySQL binlog.
 *
 * <ol>
 *   <li><b>Read</b>: log records after the slot position. Changes are buffered per
 *       transaction and released only at its COMMIT record, so an uncommitted or crashed
 *       transaction is never published, and events come out in commit order.</li>
 *   <li><b>Publish</b>: in that order; stop at the first retryable failure. {@link #step} then
 *       pauses for a jittered back-off: the log is one ordered stream, so nothing behind the
 *       failed event may go out before it.</li>
 *   <li><b>Store position</b>: advance the slot to the COMMIT of the last transaction whose
 *       events were all acknowledged. A crash before this step means the same events are
 *       read and published again after the restart (at least once).</li>
 * </ol>
 * Compared with polling: no claim queries and no "mark sent" writes (the outbox rows can be
 * deleted in the same transaction that inserted them), lag of a few milliseconds instead of
 * half a polling interval, and per-aggregate order for free (commit order). The costs: one
 * reader per database log (it does not scale out by adding relays), access to the
 * replication protocol, and a slot that pins the log: if the reader stops, the database
 * cannot truncate its log and the disk fills.
 *
 * @author Animesh Kumar Dubey
 */
public final class CdcRelay {

    /**
     * Events read from the log, ready to publish.
     *
     * @param events      outbox inserts in commit order, each with the LSN of its COMMIT
     * @param endLsn      the position to store once everything here is published
     * @param recordsRead log records read
     */
    public record Batch(List<Pending> events, long endLsn, int recordsRead) {
    }

    /**
     * One event and the COMMIT LSN of its transaction.
     *
     * @param event     the outbox row as inserted
     * @param commitLsn the transaction's COMMIT record
     */
    public record Pending(OutboxEvent event, long commitLsn) {
    }

    /**
     * Outcome of a publish.
     *
     * @param published    events acknowledged
     * @param deadLettered events refused for good (dead letter row written, marker published)
     * @param safeLsn      the position that may now be stored
     * @param failure      a retryable error that stopped the batch, or null
     */
    public record Published(int published, int deadLettered, long safeLsn, String failure) {
    }

    private final String relayId;
    private final Outbox outbox;
    private final Database db;
    private final MessageBroker broker;
    private final String slot;
    private final int maxRecords;
    private final PublishObserver observer;
    private final Backoff backoff;
    private final Random random;
    private long position;
    private long pausedUntilMs;
    private int consecutiveFailures;
    private boolean crashed;
    private boolean crashAfterPublish;
    private long recordsRead;
    private long published;
    private long publishFailures;
    private long reads;

    /**
     * Creates the relay and its replication slot (at the current end of the log, so create
     * it before the first write you want published).
     *
     * @param relayId    relay id
     * @param outbox     the outbox (in {@code CDC} mode, its table stays empty)
     * @param broker     where to publish
     * @param slot       the replication slot name
     * @param maxRecords log records read per step (more if one transaction is longer than that)
     * @param observer   told about every acknowledged publish
     */
    public CdcRelay(String relayId, Outbox outbox, MessageBroker broker, String slot, int maxRecords,
                    PublishObserver observer) {
        this(relayId, outbox, broker, slot, maxRecords, observer, RelayConfig.defaults().backoff(), 1);
    }

    /**
     * Creates the relay with its own back-off.
     *
     * @param relayId    relay id
     * @param outbox     the outbox (in {@code CDC} mode, its table stays empty)
     * @param broker     where to publish
     * @param slot       the replication slot name
     * @param maxRecords log records read per step (more if one transaction is longer than that)
     * @param observer   told about every acknowledged publish
     * @param backoff    pause of {@link #step} after a retryable publish failure
     * @param seed       seed for the back-off jitter
     */
    public CdcRelay(String relayId, Outbox outbox, MessageBroker broker, String slot, int maxRecords,
                    PublishObserver observer, Backoff backoff, long seed) {
        if (maxRecords < 1) {
            throw new IllegalArgumentException("maxRecords must be >= 1");
        }
        this.relayId = relayId;
        this.outbox = outbox;
        this.db = outbox.db();
        this.broker = broker;
        this.slot = slot;
        this.maxRecords = maxRecords;
        this.observer = observer;
        this.backoff = backoff;
        this.random = new Random(seed);
        this.position = db.createSlot(slot);
    }

    /** @return the relay id */
    public String id() {
        return relayId;
    }

    /**
     * Reads the next committed outbox inserts from the log.
     *
     * @return the batch (possibly empty; {@code endLsn} may still move past other tables'
     *         transactions)
     */
    public synchronized Batch read() {
        ensureUp();
        reads++;
        int limit = maxRecords;
        while (true) {
            List<WalRecord> records = db.wal().readFrom(position + 1, limit);
            recordsRead += records.size();
            Batch batch = decode(records, position);
            if (batch.endLsn() > position || records.size() < limit) {
                return batch;
            }
            // A full read without one COMMIT: a transaction longer than the limit. Read further, or
            // the relay would read these same records for ever and publish nothing again.
            limit = (int) Math.min(Integer.MAX_VALUE, limit * 2L);
        }
    }

    /** The outbox inserts of the transactions whose COMMIT is in {@code records}, in commit order. */
    static Batch decode(List<WalRecord> records, long position) {
        Map<Long, List<OutboxEvent>> open = new HashMap<>();
        List<Pending> out = new ArrayList<>();
        long end = position;
        for (WalRecord r : records) {
            switch (r.kind()) {
                case PUT -> {
                    if (Outbox.TABLE.equals(r.table()) && r.value() instanceof OutboxEvent ev
                            && ev.status() == OutboxEvent.Status.PENDING && ev.claimToken() == null) {
                        open.computeIfAbsent(r.txId(), t -> new ArrayList<>()).add(ev);
                    }
                }
                case COMMIT -> {
                    for (OutboxEvent ev : open.getOrDefault(r.txId(), List.of())) {
                        out.add(new Pending(ev, r.lsn()));
                    }
                    open.remove(r.txId());
                    end = r.lsn();
                }
                case DELETE, SEQUENCE -> {
                    // deletes of outbox rows are the CDC-mode cleanup; sequences are not events
                }
            }
        }
        return new Batch(List.copyOf(out), end, records.size());
    }

    /**
     * Publishes a batch in commit order.
     *
     * @param batch from {@link #read}
     * @return what was acknowledged and the position that is now safe to store
     */
    public synchronized Published publish(Batch batch) {
        ensureUp();
        long now = db.clock().millis();
        int ok = 0;
        int dead = 0;
        long safe = position;
        long currentCommit = -1;
        for (Pending p : batch.events()) {
            if (p.commitLsn() != currentCommit) {
                // every event of the previous transaction is acknowledged
                safe = currentCommit == -1 ? position : currentCommit;
                currentCommit = p.commitLsn();
            }
            OutboxEvent ev = p.event();
            try {
                send(ev.eventId(), ev, ev.type(), ev.payload());
                ok++;
            } catch (PublishException e) {
                if (e.retryable()) {
                    publishFailures++;
                    return new Published(ok, dead, safe, e.getMessage());
                }
                Transaction tx = db.begin();
                outbox.recordDeadLetter(tx, ev, e.getMessage(), now);
                tx.commit();
                try {
                    send(ev.eventId(), ev, OutboxEvent.DEAD_LETTERED, "");
                } catch (PublishException markerFailed) {
                    publishFailures++;
                    return new Published(ok, dead, safe, markerFailed.getMessage());
                }
                dead++;
            }
        }
        return new Published(ok, dead, batch.endLsn(), null);
    }

    private void send(String eventId, OutboxEvent ev, String type, String payload) throws PublishException {
        Message stored = broker.publish(Message.of(eventId, ev.aggregateId(), ev.aggregateSeq(), type, payload,
                ev.createdAtMs(), relayId));
        published++;
        observer.published(stored);
    }

    /**
     * Stores the position in the replication slot (durable).
     *
     * @param result from {@link #publish}
     */
    public synchronized void storePosition(Published result) {
        ensureUp();
        if (crashAfterPublish) {
            crashAfterPublish = false;
            crashed = true;
            throw new SimulatedCrashException(relayId + " after publishing, before storing the log position");
        }
        if (result.safeLsn() > position) {
            db.advanceSlot(slot, result.safeLsn());
            position = result.safeLsn();
        }
    }

    /**
     * Read, publish and store once; does nothing while backing off from a failed publish.
     *
     * @return events acknowledged
     */
    public synchronized int step() {
        ensureUp();
        long now = db.clock().millis();
        if (now < pausedUntilMs) {
            return 0;
        }
        Published p = publish(read());
        storePosition(p);
        if (p.failure() == null) {
            consecutiveFailures = 0;
        } else {
            pausedUntilMs = now + backoff.delayMs(++consecutiveFailures, random);
        }
        return p.published();
    }

    /** Arms a crash between the next publish and its position store. */
    public synchronized void crashAfterNextPublish() {
        crashAfterPublish = true;
    }

    /** Restarts after a crash: the position is reloaded from the slot, the back-off is forgotten. */
    public synchronized void restart() {
        crashed = false;
        crashAfterPublish = false;
        pausedUntilMs = 0;
        consecutiveFailures = 0;
        position = db.slotPosition(slot);
    }

    /** @return true while crashed */
    public synchronized boolean isCrashed() {
        return crashed;
    }

    /** @return the last stored position */
    public synchronized long position() {
        return position;
    }

    /** @return counters */
    public synchronized Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("relay", relayId);
        m.put("crashed", crashed);
        m.put("position", position);
        m.put("logEnd", db.wal().lastLsn());
        m.put("reads", reads);
        m.put("recordsRead", recordsRead);
        m.put("published", published);
        m.put("publishFailures", publishFailures);
        return m;
    }

    private void ensureUp() {
        if (crashed) {
            throw new SimulatedCrashException(relayId + " is down");
        }
    }
}
