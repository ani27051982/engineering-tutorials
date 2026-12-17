package com.tutorials.outbox.store;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One database transaction. Writes are buffered (and visible to this transaction's own
 * reads) until {@link Database#commit}; nothing reaches the tables or the log before then.
 * Every write is kept as its own operation, in order, so an insert followed by a delete of
 * the same row in one transaction leaves an empty table but two records in the log (the
 * trick log-tailing outboxes use; see {@code Outbox.Mode.CDC}).
 *
 * @author Animesh Kumar Dubey
 */
public final class Transaction {

    /** One buffered write; a null value is a delete. */
    record Op(String table, String key, Object value) {
    }

    /** Receives rows from {@link #scan}. */
    @FunctionalInterface
    public interface ScanVisitor {

        /**
         * One row.
         *
         * @param key           the row key
         * @param value         the committed value
         * @param lockedByOther true if another open transaction holds the row lock
         * @return false to stop the scan
         */
        boolean visit(String key, Object value, boolean lockedByOther);
    }

    private static final Object TOMBSTONE = new Object();

    private final Database db;
    private final long id;
    private final List<Op> ops = new ArrayList<>();
    private final Map<String, Object> ownWrites = new HashMap<>();
    private final Map<String, Long> versionChecks = new LinkedHashMap<>();
    private final Set<String> heldLocks = new LinkedHashSet<>();
    private boolean closed;

    Transaction(Database db, long id) {
        this.db = db;
        this.id = id;
    }

    /** @return the transaction id (also written into its log records) */
    public long id() {
        return id;
    }

    /**
     * Reads a row: this transaction's own write if any, otherwise the committed value.
     *
     * @param table table name
     * @param key   row key
     * @return the value, or null
     */
    public Object get(String table, String key) {
        ensureOpen();
        Object own = ownWrites.get(Database.lockKey(table, key));
        if (own != null) {
            return own == TOMBSTONE ? null : own;
        }
        Row row = db.readRow(table, key);
        return row == null ? null : row.value();
    }

    /**
     * Reads the committed version of a row (0 if it does not exist), for a later
     * {@link #putIfVersion}.
     *
     * @param table table name
     * @param key   row key
     * @return the version
     */
    public long version(String table, String key) {
        ensureOpen();
        Row row = db.readRow(table, key);
        return row == null ? 0 : row.version();
    }

    /**
     * Inserts or replaces a row.
     *
     * @param table table name
     * @param key   row key
     * @param value the new value (not null)
     */
    public void put(String table, String key, Object value) {
        ensureOpen();
        if (value == null) {
            throw new IllegalArgumentException("use delete");
        }
        ops.add(new Op(table, key, value));
        ownWrites.put(Database.lockKey(table, key), value);
    }

    /**
     * Writes a row only if, at commit, it is still at the version this transaction read
     * (0 means "must not exist yet"). Otherwise commit throws {@link ConflictException}.
     *
     * @param table           table name
     * @param key             row key
     * @param value           the new value
     * @param expectedVersion the version that was read
     */
    public void putIfVersion(String table, String key, Object value, long expectedVersion) {
        versionChecks.putIfAbsent(Database.lockKey(table, key), expectedVersion);
        put(table, key, value);
    }

    /**
     * Deletes a row.
     *
     * @param table table name
     * @param key   row key
     */
    public void delete(String table, String key) {
        ensureOpen();
        ops.add(new Op(table, key, null));
        ownWrites.put(Database.lockKey(table, key), TOMBSTONE);
    }

    /**
     * Visits committed rows with keys in {@code [from, to)} in key order, telling the
     * visitor which rows other transactions hold locked (for SKIP LOCKED).
     *
     * @param table   table name
     * @param from    first key (inclusive)
     * @param to      end key (exclusive)
     * @param visitor returns false to stop
     * @return rows visited
     */
    public int scan(String table, String from, String to, ScanVisitor visitor) {
        ensureOpen();
        return db.scan(table, from, to, id, visitor);
    }

    /**
     * Takes a row lock until commit or abort, without waiting.
     *
     * @param table table name
     * @param key   row key
     * @return false if another transaction holds it (the caller skips the row)
     */
    public boolean tryLock(String table, String key) {
        ensureOpen();
        if (db.tryLock(table, key, id)) {
            heldLocks.add(Database.lockKey(table, key));
            return true;
        }
        return false;
    }

    /** Commits (shortcut for {@code db.commit(this)}). */
    public void commit() {
        db.commit(this);
    }

    /** Aborts (shortcut for {@code db.abort(this)}). */
    public void abort() {
        if (!closed) {
            db.abort(this);
        }
    }

    List<Op> ops() {
        return ops;
    }

    Map<String, Long> versionChecks() {
        return versionChecks;
    }

    Set<String> heldLocks() {
        return heldLocks;
    }

    void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("transaction " + id + " is closed");
        }
    }

    void close() {
        closed = true;
    }
}
