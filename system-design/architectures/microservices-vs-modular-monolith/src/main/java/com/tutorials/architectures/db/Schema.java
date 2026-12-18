package com.tutorials.architectures.db;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * The only handle a module gets to the database: it reaches the tables of ONE schema. There
 * is deliberately no method that takes another schema's name, so a module cannot join or
 * read another module's tables; it must call that module's public API. This is the "schema
 * per module, no cross-module joins" rule of the modular monolith, enforced by the type
 * system (plus the {@code ModuleDependencyChecker}, which forbids modules from importing
 * {@link Database} itself).
 *
 * <p>Every operation joins the transaction bound to the calling thread if there is one (the
 * monolith's checkout), otherwise it runs as its own small transaction.
 *
 * @author Animesh Kumar Dubey
 */
public final class Schema {

    private final Database db;
    private final String name;
    private final String owner;

    Schema(Database db, String name, String owner) {
        this.db = db;
        this.name = name;
        this.owner = owner;
    }

    /** @return the schema name */
    public String name() {
        return name;
    }

    /** @return the owning module */
    public String owner() {
        return owner;
    }

    /** @return the database label (for logs and stats) */
    public String databaseName() {
        return db.name();
    }

    private String table(String table) {
        if (!table.matches("[a-z][a-z0-9_]*")) {
            throw new IllegalArgumentException("bad table name " + table);
        }
        return name + "." + table;
    }

    /**
     * Reads one row.
     *
     * @param table table name inside this schema
     * @param key   primary key
     * @param type  the record type stored there
     * @param <T>   that type
     * @return the value or null
     */
    public <T> T get(String table, String key, Class<T> type) {
        return inTransaction(() -> type.cast(db.currentTx().get(table(table), key)));
    }

    /**
     * Inserts or replaces one row.
     *
     * @param table table name
     * @param key   primary key
     * @param value an immutable record
     */
    public void put(String table, String key, Object value) {
        if (value == null) {
            throw new IllegalArgumentException("use delete");
        }
        inTransaction(() -> {
            db.currentTx().put(table(table), key, value);
            return null;
        });
    }

    /**
     * Deletes one row (no error if absent).
     *
     * @param table table name
     * @param key   primary key
     */
    public void delete(String table, String key) {
        inTransaction(() -> {
            db.currentTx().delete(table(table), key);
            return null;
        });
    }

    /**
     * Every row of a table in key order, with the current transaction's own writes applied.
     *
     * @param table table name
     * @param type  record type
     * @param <T>   that type
     * @return the values
     */
    public <T> List<T> scan(String table, Class<T> type) {
        return inTransaction(() -> {
            String full = table(table);
            Tx tx = db.currentTx();
            Map<String, Object> merged = new TreeMap<>();
            for (Map.Entry<String, Database.Row> e : db.committedScan(full)) {
                merged.put(e.getKey(), e.getValue().value());
            }
            for (Map.Entry<Tx.Key, Object> w : tx.writes.entrySet()) {
                if (w.getKey().table().equals(full)) {
                    if (w.getValue() == Tx.DELETED) {
                        merged.remove(w.getKey().key());
                    } else {
                        merged.put(w.getKey().key(), w.getValue());
                    }
                }
            }
            List<T> out = new ArrayList<>();
            for (Object v : merged.values()) {
                out.add(type.cast(v));
            }
            return out;
        });
    }

    /**
     * Runs work atomically: one local transaction, or part of the caller's transaction if one
     * is open on this thread (in the monolith that can include other modules' schemas).
     *
     * @param work the unit of work
     * @param <T>  result type
     * @return the result
     */
    public <T> T inTransaction(Supplier<T> work) {
        return db.inTransaction(work);
    }

    /**
     * As {@link #inTransaction(Supplier)}, retrying on a write conflict.
     *
     * @param maxAttempts at least 1
     * @param work        must be safe to run again
     * @param <T>         result type
     * @return the result
     */
    public <T> T inTransaction(int maxAttempts, Supplier<T> work) {
        return db.inTransaction(maxAttempts, work);
    }
}
