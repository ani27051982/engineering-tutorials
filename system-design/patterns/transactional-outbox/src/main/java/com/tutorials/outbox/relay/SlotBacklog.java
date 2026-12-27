package com.tutorials.outbox.relay;

import com.tutorials.outbox.outbox.OutboxStats;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.WalRecord;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * How far the log-tailing relay is behind: events committed to the log after the position
 * stored in its replication slot.
 *
 * <p>In CDC mode the outbox table is always empty, so counting pending rows says 0 even while
 * nothing is being published. Back-pressure and the alert on the oldest pending event need this
 * number instead. Each call reads only the log records added since the last call and keeps one
 * small entry per unpublished event, so the count costs no table scan.
 *
 * @author Animesh Kumar Dubey
 */
public final class SlotBacklog {

    private record Unpublished(long commitLsn, int partition, long createdAtMs) {
    }

    private final Database db;
    private final String slot;
    private final long[] perPartition;
    private final Deque<Unpublished> unpublished = new ArrayDeque<>();
    private long seenLsn;

    /**
     * Creates the counter.
     *
     * @param db         the database whose log the relay reads
     * @param slot       the relay's slot (it must exist)
     * @param partitions outbox partitions
     */
    public SlotBacklog(Database db, String slot, int partitions) {
        this.db = db;
        this.slot = slot;
        this.perPartition = new long[partitions];
        this.seenLsn = db.slotPosition(slot);
    }

    /** @return events committed but not yet published and stored as such in the slot */
    public synchronized long pendingCount() {
        catchUp();
        return unpublished.size();
    }

    /**
     * The table's counters with the pending part taken from the log.
     *
     * @param table counters of the (empty) outbox table
     * @param now   the current time
     * @return the same counters with pending events and the oldest age as the slot sees them
     */
    public synchronized OutboxStats stats(OutboxStats table, long now) {
        catchUp();
        List<Long> pending = new ArrayList<>();
        for (long n : perPartition) {
            pending.add(n);
        }
        long age = unpublished.isEmpty() ? 0 : Math.max(0, now - unpublished.peekFirst().createdAtMs());
        return new OutboxStats(pending, table.rowsPerPartition(), unpublished.size(), table.sentNotDeleted(),
                table.deadLettered(), age);
    }

    private void catchUp() {
        List<WalRecord> records = db.readPastSlot(slot, seenLsn);
        if (!records.isEmpty()) {
            CdcRelay.Batch batch = CdcRelay.decode(records, records.get(0).lsn() - 1);
            for (CdcRelay.Pending p : batch.events()) {
                unpublished.addLast(new Unpublished(p.commitLsn(), p.event().partition(), p.event().createdAtMs()));
                perPartition[p.event().partition()]++;
            }
            seenLsn = batch.endLsn();
        }
        long stored = db.slotPosition(slot);
        while (!unpublished.isEmpty() && unpublished.peekFirst().commitLsn() <= stored) {
            perPartition[unpublished.pollFirst().partition()]--;
        }
    }
}
