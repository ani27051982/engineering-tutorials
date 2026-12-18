package com.tutorials.architectures.db;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One transaction: the versions of the rows it read and the writes it will apply at commit.
 * Reads see the transaction's own writes first (read-your-writes inside a transaction),
 * then committed rows. Nothing is visible to other transactions before {@link Database#commit}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Tx {

    /** A row address: {@code schema.table} and key. */
    record Key(String table, String key) {
        @Override
        public String toString() {
            return table + "/" + key;
        }
    }

    static final Object DELETED = new Object();

    final Database db;
    final long id;
    final Map<Key, Long> readVersions = new HashMap<>();
    final Map<Key, Object> writes = new LinkedHashMap<>();
    boolean done;

    Tx(Database db, long id) {
        this.db = db;
        this.id = id;
    }

    void checkOpen() {
        if (done) {
            throw new IllegalStateException("transaction " + id + " already finished");
        }
    }

    Object get(String table, String key) {
        checkOpen();
        Key k = new Key(table, key);
        if (writes.containsKey(k)) {
            Object v = writes.get(k);
            return v == DELETED ? null : v;
        }
        Database.Row row = db.committed(table, key);
        readVersions.putIfAbsent(k, row == null ? 0L : row.version());
        return row == null ? null : row.value();
    }

    void put(String table, String key, Object value) {
        checkOpen();
        writes.put(new Key(table, key), value);
    }

    void delete(String table, String key) {
        checkOpen();
        writes.put(new Key(table, key), DELETED);
    }

    /** @return the transaction id */
    public long id() {
        return id;
    }

    /** @return true once committed or rolled back */
    public boolean done() {
        return done;
    }

    /** Commits (see {@link Database#commit}). */
    public void commit() {
        db.commit(this);
    }

    /** Rolls back. */
    public void rollback() {
        db.rollback(this);
    }
}
