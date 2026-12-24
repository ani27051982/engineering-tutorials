package com.tutorials.changelog.db;

import com.tutorials.changelog.support.Hashing;
import com.tutorials.changelog.support.TimeSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The source of truth: an in-memory {@code items} table with a commit log. A write changes the
 * row and appends the log record in one step, so there is never a committed change without its
 * record. That is the property the whole lesson rests on.
 *
 * <p>The log has one partition per shard, chosen by the item id, so one item's changes are in
 * order within a partition while changes of different items may be read in any order. Commit
 * versions come from one counter. A real sharded database needs a comparable commit timestamp
 * for that (see the README on versions across shards).
 *
 * @author Animesh Kumar Dubey
 */
public final class Database {

    private final Map<String, Row> rows = new TreeMap<>();
    private final Map<String, TreeSet<String>> byCategory = new HashMap<>();
    private final List<CommitLog> logs = new ArrayList<>();
    private final TimeSource clock;
    private long version;
    private long reads;
    private long writes;

    /**
     * Creates an empty database.
     *
     * @param partitions log partitions, at least 1
     * @param clock      gives commit times
     */
    public Database(int partitions, TimeSource clock) {
        for (int i = 0; i < partitions; i++) {
            logs.add(new CommitLog());
        }
        this.clock = clock;
    }

    /**
     * Inserts or replaces a row.
     *
     * @param id       item id
     * @param category its category; null keeps the current one ({@code general} for a new item)
     * @param value    its data
     * @return the committed change
     */
    public synchronized Change put(String id, String category, String value) {
        Row before = rows.get(id);
        String kept = before == null ? "general" : before.category();
        return commit(before, new Row(id, category == null ? kept : category, value));
    }

    /**
     * Deletes a row.
     *
     * @param id item id
     * @return the committed change, or null when there was no such row (nothing is logged)
     */
    public synchronized Change delete(String id) {
        Row before = rows.get(id);
        return before == null ? null : commit(before, null);
    }

    private Change commit(Row before, Row after) {
        String id = before == null ? after.id() : before.id();
        if (before != null) {
            rows.remove(id);
            byCategory.get(before.category()).remove(id);
        }
        if (after != null) {
            rows.put(id, after);
            byCategory.computeIfAbsent(after.category(), c -> new TreeSet<>()).add(id);
        }
        int partition = Hashing.bucket(id, logs.size());
        CommitLog log = logs.get(partition);
        Change change = new Change(partition, log.next(), ++version, before, after, clock.micros());
        log.append(change);
        writes++;
        return change;
    }

    /**
     * Reads the value behind a cache key and counts it as database load.
     *
     * @param key an item or category key
     * @return the value (null if there is none) and the version it was read at
     */
    public synchronized Snapshot read(String key) {
        reads++;
        return peek(key);
    }

    /**
     * Same as {@link #read}, without counting it. Checks use this.
     *
     * @param key an item or category key
     * @return the value and version
     */
    public synchronized Snapshot peek(String key) {
        if (key.startsWith(CacheKeys.ITEM)) {
            Row row = rows.get(key.substring(CacheKeys.ITEM.length()));
            return new Snapshot(row == null ? null : row.value(), version);
        }
        TreeSet<String> ids = byCategory.get(key.substring(CacheKeys.CATEGORY.length()));
        if (ids == null || ids.isEmpty()) {
            return new Snapshot(null, version);
        }
        StringBuilder list = new StringBuilder();
        for (String id : ids) {
            list.append(list.isEmpty() ? "" : ",").append(id).append('=').append(rows.get(id).value());
        }
        return new Snapshot(list.toString(), version);
    }

    /** @return every cache key that has a value now, items first */
    public synchronized List<String> keys() {
        List<String> out = new ArrayList<>();
        rows.keySet().forEach(id -> out.add(CacheKeys.item(id)));
        new TreeMap<>(byCategory).forEach((c, ids) -> {
            if (!ids.isEmpty()) {
                out.add(CacheKeys.category(c));
            }
        });
        return out;
    }

    /** @return number of log partitions */
    public int partitions() {
        return logs.size();
    }

    /**
     * @param partition from 0
     * @return that partition of the commit log
     */
    public CommitLog log(int partition) {
        return logs.get(partition);
    }

    /** @return the last commit version */
    public synchronized long version() {
        return version;
    }

    /** @return reads served */
    public synchronized long reads() {
        return reads;
    }

    /** @return commits */
    public synchronized long writes() {
        return writes;
    }
}
