package com.tutorials.writepolicies.cache;

import com.tutorials.writepolicies.db.Row;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * A write-back node's durable log: every write is appended (and fsynced) before it is
 * acknowledged, and trimmed once the database has it. It lives on the node's disk, so it
 * survives a process crash (the node's memory, its cache and dirty buffer, does not); on
 * restart the node replays what is left to the database.
 *
 * <p>This lesson models the disk: the records are kept in memory and only the simulated
 * crash ({@link CacheNode#crash()}) spares them. Stopping the server process loses them,
 * which a real log would not.
 *
 * <p>The log is compacted: only the newest record of a key is kept, because a replay needs
 * nothing older. So a hot key written while the database is down does not make it grow.
 *
 * <p>The cost is one fsync per write (or per group of writes with group commit), and the
 * writes are durable but not <i>available</i> while the node is down: until it restarts,
 * readers of those keys see the older value in the database.
 *
 * @author Animesh Kumar Dubey
 */
public final class WriteAheadLog {

    private final LinkedHashMap<String, Row> records = new LinkedHashMap<>();
    private long appended;

    /**
     * Appends one write; it replaces an older record of the same key.
     *
     * @param row the write
     */
    public synchronized void append(Row row) {
        appended++;
        Row old = records.get(row.key());
        if (old == null || old.version() < row.version()) {
            records.remove(row.key());
            records.put(row.key(), row);
        }
    }

    /**
     * Drops the record of a key once the database has it (or something newer).
     *
     * @param key     item id
     * @param version highest version flushed
     */
    public synchronized void trim(String key, long version) {
        Row r = records.get(key);
        if (r != null && r.version() <= version) {
            records.remove(key);
        }
    }

    /** @return the records not yet trimmed, oldest first */
    public synchronized List<Row> pending() {
        return new ArrayList<>(records.values());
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
