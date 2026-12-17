package com.tutorials.outbox.outbox;

import com.tutorials.outbox.store.CommitListener;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.Transaction;
import com.tutorials.outbox.support.Hashing;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The outbox table, partitioned by aggregate id.
 *
 * <p>{@link #append} is called inside the business transaction, so the event commits or
 * rolls back with the change it describes. Keys are {@code pppp:iiiiiiiiiiii} (partition,
 * then outbox id), so a range scan of one partition returns its rows in id order, and all
 * events of one aggregate are in one partition.
 *
 * <p>Two modes:
 * <ul>
 *   <li>{@link Mode#POLLING}: rows stay {@code PENDING} until a polling relay marks them
 *       {@code SENT}; a cleanup job deletes sent rows after a retention period.</li>
 *   <li>{@link Mode#CDC}: the row is inserted and deleted in the same transaction. The
 *       table stays empty; the event exists only in the write-ahead log, where the
 *       log-tailing relay reads it (the trick Debezium's outbox router documents).</li>
 * </ul>
 * A commit listener keeps per-partition counters, so the back-pressure check costs no
 * query.
 *
 * @author Animesh Kumar Dubey
 */
public final class Outbox {

    /** Outbox table name. */
    public static final String TABLE = "outbox";
    /** Dead letter table name. */
    public static final String DLQ_TABLE = "outbox_dlq";
    /** Sequence for outbox ids. */
    public static final String SEQUENCE = "outbox_id";

    /** How events leave the table. */
    public enum Mode {
        /** Rows wait for a polling relay. */
        POLLING,
        /** Rows are deleted at once; a log-tailing relay reads the WAL. */
        CDC
    }

    private final Database db;
    private final int partitions;
    private final Mode mode;
    private final long[] pending;
    private final long[] rows;
    private long deadLettered;

    /**
     * Creates the outbox over an existing database.
     *
     * @param db         the database the business tables live in
     * @param partitions number of outbox partitions
     * @param mode       polling or log tailing
     */
    public Outbox(Database db, int partitions, Mode mode) {
        if (partitions < 1 || partitions > 9_999) {
            throw new IllegalArgumentException("partitions must be 1..9999");
        }
        this.db = db;
        this.partitions = partitions;
        this.mode = mode;
        this.pending = new long[partitions];
        this.rows = new long[partitions];
        db.addListener(new CommitListener() {
            @Override
            public void onChange(String table, String key, Object before, Object after) {
                count(table, before, after);
            }

            @Override
            public void onReset() {
                recount();
            }
        });
    }

    /** @return the database */
    public Database db() {
        return db;
    }

    /** @return number of partitions */
    public int partitions() {
        return partitions;
    }

    /** @return the mode */
    public Mode mode() {
        return mode;
    }

    /**
     * The partition of an aggregate.
     *
     * @param aggregateId aggregate id
     * @return its partition
     */
    public int partitionOf(String aggregateId) {
        return Hashing.bucket(aggregateId, partitions);
    }

    /**
     * Adds an event to the transaction (in CDC mode, also its delete).
     *
     * @param tx           the business transaction
     * @param aggregateId  aggregate id
     * @param aggregateSeq the aggregate's version after this change
     * @param type         event type
     * @param payload      event body
     * @return the row as written
     */
    public OutboxEvent append(Transaction tx, String aggregateId, long aggregateSeq, String type, String payload) {
        long id = db.nextVal(SEQUENCE);
        OutboxEvent ev = OutboxEvent.pending(id, partitionOf(aggregateId), aggregateId, aggregateSeq, type, payload,
                db.clock().millis());
        tx.put(TABLE, key(ev.partition(), id), ev);
        if (mode == Mode.CDC) {
            tx.delete(TABLE, key(ev.partition(), id));
        }
        return ev;
    }

    /**
     * @param partition partition
     * @param id        outbox id
     * @return the row key
     */
    public static String key(int partition, long id) {
        return String.format("%04d:%012d", partition, id);
    }

    /**
     * @param partition partition
     * @return first key of the partition (inclusive)
     */
    public static String from(int partition) {
        return String.format("%04d:", partition);
    }

    /**
     * @param partition partition
     * @return end key of the partition (exclusive; ';' sorts right after ':')
     */
    public static String to(int partition) {
        return String.format("%04d;", partition);
    }

    /**
     * Moves an event to the dead letter table and leaves a {@code DeadLettered} marker with
     * the same aggregate sequence in its place, so consumers waiting for that sequence
     * number can move on.
     *
     * @param tx     the relay's transaction
     * @param ev     the event
     * @param reason why the broker refused it
     * @param now    the current time
     */
    public void deadLetter(Transaction tx, OutboxEvent ev, String reason, long now) {
        recordDeadLetter(tx, ev, reason, now);
        tx.put(TABLE, key(ev.partition(), ev.id()), ev.deadLetterMarker());
    }

    /**
     * Only writes the dead letter row (the log-tailing relay publishes the marker itself,
     * because a marker row would reach the log after newer events of the same aggregate).
     *
     * @param tx     the relay's transaction
     * @param ev     the event
     * @param reason why the broker refused it
     * @param now    the current time
     */
    public void recordDeadLetter(Transaction tx, OutboxEvent ev, String reason, long now) {
        tx.put(DLQ_TABLE, ev.eventId(), new DeadLetter(ev, reason, now));
    }

    /**
     * Deletes sent rows older than the retention period (the job that keeps claim scans
     * short). One transaction per partition, at most {@code maxPerPartition} rows each.
     *
     * @param now             the current time
     * @param retentionMs     keep sent rows at least this long (for debugging and replays)
     * @param maxPerPartition delete at most this many per partition per run
     * @return rows deleted
     */
    public int cleanup(long now, long retentionMs, int maxPerPartition) {
        int deleted = 0;
        for (int p = 0; p < partitions; p++) {
            Transaction tx = db.begin();
            List<String> doomed = new ArrayList<>();
            tx.scan(TABLE, from(p), to(p), (k, v, locked) -> {
                OutboxEvent ev = (OutboxEvent) v;
                if (ev.status() == OutboxEvent.Status.SENT && ev.sentAtMs() <= now - retentionMs && !locked) {
                    doomed.add(k);
                }
                return doomed.size() < maxPerPartition;
            });
            doomed.forEach(k -> tx.delete(TABLE, k));
            if (doomed.isEmpty()) {
                tx.abort();
            } else {
                tx.commit();
                deleted += doomed.size();
            }
        }
        return deleted;
    }

    /**
     * @param now the current time
     * @return counters plus the age of the oldest pending row (found without charging load)
     */
    public OutboxStats stats(long now) {
        List<Long> pend = new ArrayList<>();
        List<Long> all = new ArrayList<>();
        long oldest = Long.MAX_VALUE;
        long totalPending = 0;
        long sentRows = 0;
        synchronized (this) {
            for (int p = 0; p < partitions; p++) {
                pend.add(pending[p]);
                all.add(rows[p]);
                totalPending += pending[p];
                sentRows += rows[p] - pending[p];
            }
        }
        if (totalPending > 0) {
            for (int p = 0; p < partitions; p++) {
                for (Object v : db.rows(TABLE, from(p), to(p)).values()) {
                    OutboxEvent ev = (OutboxEvent) v;
                    if (ev.status() == OutboxEvent.Status.PENDING) {
                        oldest = Math.min(oldest, ev.createdAtMs());
                        break;
                    }
                }
            }
        }
        return new OutboxStats(pend, all, totalPending, sentRows, deadLetteredCount(),
                oldest == Long.MAX_VALUE ? 0 : Math.max(0, now - oldest));
    }

    /** @return pending rows right now (a counter, no query) */
    public synchronized long pendingCount() {
        long n = 0;
        for (long v : pending) {
            n += v;
        }
        return n;
    }

    /** @return rows moved to the dead letter table */
    public synchronized long deadLetteredCount() {
        return deadLettered;
    }

    private synchronized void count(String table, Object before, Object after) {
        if (table.equals(DLQ_TABLE)) {
            if (before == null && after != null) {
                deadLettered++;
            }
            return;
        }
        if (!table.equals(TABLE)) {
            return;
        }
        if (before instanceof OutboxEvent b) {
            rows[b.partition()]--;
            if (b.status() == OutboxEvent.Status.PENDING) {
                pending[b.partition()]--;
            }
        }
        if (after instanceof OutboxEvent a) {
            rows[a.partition()]++;
            if (a.status() == OutboxEvent.Status.PENDING) {
                pending[a.partition()]++;
            }
        }
    }

    private synchronized void recount() {
        java.util.Arrays.fill(pending, 0);
        java.util.Arrays.fill(rows, 0);
        for (int p = 0; p < partitions; p++) {
            for (Map.Entry<String, Object> e : db.rows(TABLE, from(p), to(p)).entrySet()) {
                count(TABLE, null, e.getValue());
            }
        }
        deadLettered = db.rows(DLQ_TABLE, "", "\uffff").size();
    }
}
