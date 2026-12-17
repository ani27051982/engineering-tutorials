package com.tutorials.writepolicies.cache;

import com.tutorials.writepolicies.db.Row;
import java.util.ArrayList;
import java.util.List;

/**
 * A write-back node's durable log: every write is appended (and fsynced) before it is
 * acknowledged, and trimmed once the database has it. It lives on the node's disk, so it
 * survives a process crash (the node's memory, its cache and dirty buffer, does not); on
 * restart the node replays what is left to the database.
 *
 * <p>The cost is one fsync per write (or per group of writes with group commit), and the
 * writes are durable but not <i>available</i> while the node is down: until it restarts,
 * readers of those keys see the older value in the database.
 *
 * @author Animesh Kumar Dubey
 */
public final class WriteAheadLog {

    private final List<Row> records = new ArrayList<>();
    private long appended;

    /**
     * Appends one write.
     *
     * @param row the write
     */
    public synchronized void append(Row row) {
        records.add(row);
        appended++;
    }

    /**
     * Drops records the database now has: every record of {@code key} up to {@code version}.
     *
     * @param key     item id
     * @param version highest version flushed
     */
    public synchronized void trim(String key, long version) {
        records.removeIf(r -> r.key().equals(key) && r.version() <= version);
    }

    /** @return the records not yet trimmed, oldest first */
    public synchronized List<Row> pending() {
        return new ArrayList<>(records);
    }

    /** Empties the log (after a replay). */
    public synchronized void clear() {
        records.clear();
    }

    /** @return records appended since creation */
    public synchronized long appended() {
        return appended;
    }

    /** @return records not yet trimmed */
    public synchronized int size() {
        return records.size();
    }
}
