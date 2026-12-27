package com.tutorials.architectures.db;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * A small in-memory relational-style database: named schemas, tables of versioned rows, and
 * ACID transactions with optimistic concurrency control.
 *
 * <p>The modular monolith runs on ONE {@code Database} with one schema per module
 * ({@code catalog}, {@code cart}, {@code inventory}, {@code payments}, {@code orders}); the
 * microservices each get their OWN {@code Database} with the same single schema. The module
 * code is identical: it only ever holds a {@link Schema} handle for its own schema. What
 * changes with the deployment is what a transaction can cover: in the monolith one
 * transaction can change rows of every module at once (still no cross-module joins: no
 * handle reaches another module's tables), in the microservices a transaction stops at the
 * service's own database.
 *
 * <p>Transactions:
 * <ul>
 *   <li>{@link #inTransaction(Supplier)} runs work in a transaction bound to the calling
 *       thread; a nested call joins the outer transaction, which is how the monolith's
 *       checkout makes the modules' writes one atomic commit without the modules knowing.</li>
 *   <li>Reads remember the version of each row they saw; {@link #commit} checks those versions
 *       under one lock and refuses with {@link ConflictException} if another transaction
 *       changed a row in between (serializable for the rows read; phantoms are not tracked).
 *       {@link #inTransaction(int, Supplier)} retries the whole unit of work on a conflict.</li>
 *   <li>{@code validateReads = false} turns the check off: the lost-update anomaly (two
 *       buyers both get the last unit) that a regression test demonstrates.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class Database {

    /** One committed row: the stored value (an immutable record) and its version. */
    record Row(Object value, long version) {
    }

    private final String name;
    private final boolean validateReads;
    private final Map<String, TreeMap<String, Row>> tables = new HashMap<>();
    /** The last row version handed out (guarded by this). */
    private long versions;
    private final Map<String, String> schemaOwners = new LinkedHashMap<>();
    private final ThreadLocal<Tx> current = new ThreadLocal<>();
    private final AtomicLong txIds = new AtomicLong();
    private final AtomicLong commits = new AtomicLong();
    private final AtomicLong readOnly = new AtomicLong();
    private final AtomicLong rollbacks = new AtomicLong();
    private final AtomicLong conflicts = new AtomicLong();
    private final AtomicLong statements = new AtomicLong();
    private final AtomicLong rowsWritten = new AtomicLong();

    /**
     * Creates a database with optimistic concurrency control on.
     *
     * @param name a label for stats and metrics, for example {@code shop-db} or {@code inventory-db}
     */
    public Database(String name) {
        this(name, true);
    }

    /**
     * Creates a database.
     *
     * @param name          a label for stats and metrics
     * @param validateReads false only to demonstrate the lost-update anomaly
     */
    public Database(String name, boolean validateReads) {
        this.name = name;
        this.validateReads = validateReads;
    }

    /** @return the label */
    public String name() {
        return name;
    }

    /**
     * Creates a schema and hands its only handle to the module that owns it. A second claim
     * by another owner is refused: a module cannot obtain a handle to a schema it does not
     * own, so it cannot read or join another module's tables.
     *
     * @param schema the schema name, for example {@code inventory}
     * @param owner  the owning module
     * @return the handle
     * @throws SchemaOwnershipException if another owner already claimed the schema
     */
    public synchronized Schema claimSchema(String schema, String owner) {
        if (!schema.matches("[a-z][a-z0-9_]*")) {
            throw new IllegalArgumentException("bad schema name " + schema);
        }
        String previous = schemaOwners.putIfAbsent(schema, owner);
        if (previous != null && !previous.equals(owner)) {
            throw new SchemaOwnershipException("schema " + schema + " is owned by module " + previous
                    + "; module " + owner + " must call its public API instead");
        }
        return new Schema(this, schema, owner);
    }

    /** @return schema name to owning module, in creation order */
    public synchronized Map<String, String> schemas() {
        return new LinkedHashMap<>(schemaOwners);
    }

    /**
     * Runs work in a transaction. If the calling thread is already in a transaction of this
     * database, the work joins it (and commits with it).
     *
     * @param work the unit of work
     * @param <T>  result type
     * @return the work's result
     */
    public <T> T inTransaction(Supplier<T> work) {
        Tx outer = current.get();
        if (outer != null) {
            return work.get();
        }
        Tx tx = begin();
        current.set(tx);
        try {
            T result = work.get();
            commit(tx);
            return result;
        } catch (RuntimeException e) {
            if (!tx.done) {
                rollback(tx);
            }
            throw e;
        } finally {
            current.remove();
        }
    }

    /**
     * Runs work in a transaction and retries it from the start on a write conflict.
     *
     * @param maxAttempts at least 1
     * @param work        the unit of work; must be safe to run again
     * @param <T>         result type
     * @return the work's result
     * @throws ConflictException if every attempt conflicted
     */
    public <T> T inTransaction(int maxAttempts, Supplier<T> work) {
        if (current.get() != null) {
            return work.get();
        }
        ConflictException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return inTransaction(work);
            } catch (ConflictException e) {
                last = e;
            }
        }
        throw last;
    }

    /**
     * Starts an explicit transaction that is not bound to the thread. Tests use it with
     * {@link #bind} to interleave two transactions step by step.
     *
     * @return the transaction
     */
    public Tx begin() {
        return new Tx(this, txIds.incrementAndGet());
    }

    /**
     * Runs work with the given transaction bound to the calling thread (without committing).
     *
     * @param tx   an open transaction of this database
     * @param work what to run
     * @param <T>  result type
     * @return the work's result
     */
    public <T> T bind(Tx tx, Supplier<T> work) {
        if (tx.db != this) {
            throw new IllegalArgumentException("transaction of another database");
        }
        Tx previous = current.get();
        current.set(tx);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                current.remove();
            } else {
                current.set(previous);
            }
        }
    }

    /** @return the transaction bound to the calling thread, or null */
    Tx currentTx() {
        return current.get();
    }

    synchronized Row committed(String table, String key) {
        statements.incrementAndGet();
        TreeMap<String, Row> t = tables.get(table);
        return t == null ? null : t.get(key);
    }

    synchronized List<Map.Entry<String, Row>> committedScan(String table) {
        statements.incrementAndGet();
        TreeMap<String, Row> t = tables.get(table);
        return t == null ? List.of() : new ArrayList<>(t.entrySet());
    }

    /**
     * Commits: checks every version the transaction read (when validation is on), then applies
     * every write atomically. Versions come from one counter for the whole database, so a row
     * that was deleted and inserted again never gets back a version an older transaction saw.
     *
     * @param tx the transaction
     * @throws ConflictException if a row read by the transaction changed since
     */
    public synchronized void commit(Tx tx) {
        tx.checkOpen();
        if (validateReads) {
            for (Map.Entry<Tx.Key, Long> read : tx.readVersions.entrySet()) {
                Row now = rowOf(read.getKey());
                long version = now == null ? 0 : now.version();
                if (version != read.getValue()) {
                    tx.done = true;
                    conflicts.incrementAndGet();
                    rollbacks.incrementAndGet();
                    throw new ConflictException(name + ": " + read.getKey() + " changed from version "
                            + read.getValue() + " to " + version + " during transaction " + tx.id);
                }
            }
        }
        for (Map.Entry<Tx.Key, Object> w : tx.writes.entrySet()) {
            TreeMap<String, Row> t = tables.computeIfAbsent(w.getKey().table(), k -> new TreeMap<>());
            if (w.getValue() == Tx.DELETED) {
                t.remove(w.getKey().key());
            } else {
                t.put(w.getKey().key(), new Row(w.getValue(), ++versions));
            }
            rowsWritten.incrementAndGet();
        }
        tx.done = true;
        if (tx.writes.isEmpty()) {
            readOnly.incrementAndGet();
        } else {
            commits.incrementAndGet();
        }
    }

    /**
     * Discards a transaction's writes.
     *
     * @param tx the transaction
     */
    public void rollback(Tx tx) {
        if (!tx.done) {
            tx.done = true;
            rollbacks.incrementAndGet();
        }
    }

    private Row rowOf(Tx.Key k) {
        TreeMap<String, Row> t = tables.get(k.table());
        return t == null ? null : t.get(k.key());
    }

    /**
     * Counters for tests, stats endpoints and metrics.
     *
     * @return commits, rollbacks, conflicts, statements, rows written and rows stored
     */
    public synchronized Map<String, Long> stats() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("commits", commits.get());
        m.put("readOnlyTransactions", readOnly.get());
        m.put("rollbacks", rollbacks.get());
        m.put("conflicts", conflicts.get());
        m.put("statements", statements.get());
        m.put("rowsWritten", rowsWritten.get());
        long rows = 0;
        for (TreeMap<String, Row> t : tables.values()) {
            rows += t.size();
        }
        m.put("rows", rows);
        return Collections.unmodifiableMap(m);
    }

    /** @return committed transactions that wrote at least one row */
    public long commits() {
        return commits.get();
    }

    /** @return rolled back transactions (conflicts included) */
    public long rollbacks() {
        return rollbacks.get();
    }
}
