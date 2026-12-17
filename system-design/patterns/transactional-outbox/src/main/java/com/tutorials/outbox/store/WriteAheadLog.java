package com.tutorials.outbox.store;

import java.util.ArrayList;
import java.util.List;

/**
 * The append-only write-ahead log (WAL). An in-memory list stands in for the log file;
 * "appended" means "durable" (a real database calls fsync before it acknowledges the
 * commit).
 *
 * <p>The log can be truncated only up to the older of the last checkpoint and the oldest
 * replication slot (see {@link Database#checkpoint()}): a change data capture reader that
 * falls behind, or stops, makes the log grow without bound, which is the classic way a
 * PostgreSQL replication slot fills a disk.
 *
 * @author Animesh Kumar Dubey
 */
public final class WriteAheadLog {

    private final List<WalRecord> records = new ArrayList<>();
    private long firstLsn = 1;

    synchronized long append(long txId, WalRecord.Kind kind, String table, String key, Object value) {
        long lsn = firstLsn + records.size();
        records.add(new WalRecord(lsn, txId, kind, table, key, value));
        return lsn;
    }

    /**
     * Reads records in order.
     *
     * @param fromLsn first LSN wanted (inclusive)
     * @param max     at most this many
     * @return the records, possibly empty
     * @throws IllegalStateException if {@code fromLsn} was already truncated
     */
    public synchronized List<WalRecord> readFrom(long fromLsn, int max) {
        if (fromLsn < firstLsn) {
            throw new IllegalStateException("LSN " + fromLsn + " was truncated (log starts at " + firstLsn + ")");
        }
        int from = (int) (fromLsn - firstLsn);
        int to = (int) Math.min(records.size(), (long) from + max);
        return from >= to ? List.of() : List.copyOf(records.subList(from, to));
    }

    /** @return the LSN of the last record, or {@code firstLsn - 1} when empty */
    public synchronized long lastLsn() {
        return firstLsn + records.size() - 1;
    }

    /** @return the oldest LSN still kept */
    public synchronized long firstLsn() {
        return firstLsn;
    }

    /** @return records currently kept */
    public synchronized int size() {
        return records.size();
    }

    synchronized int truncateBefore(long lsn) {
        int n = (int) Math.max(0, Math.min(records.size(), lsn - firstLsn));
        if (n > 0) {
            records.subList(0, n).clear();
            firstLsn += n;
        }
        return n;
    }
}
