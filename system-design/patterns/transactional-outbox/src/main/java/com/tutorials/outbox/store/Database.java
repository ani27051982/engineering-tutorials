package com.tutorials.outbox.store;

import com.tutorials.outbox.support.TimeSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A small transactional key-value store with a write-ahead log: just enough database to
 * show why the transactional outbox works and where it costs.
 *
 * <ul>
 *   <li><b>Atomic commit.</b> A transaction buffers its writes. {@link #commit} appends them
 *       to the {@link WriteAheadLog}, then a COMMIT record, then applies them to the tables.
 *       The business row and the outbox row are in one transaction, so a crash leaves
 *       either both or neither (see {@link CrashPoint}).</li>
 *   <li><b>Optimistic concurrency.</b> {@link Transaction#putIfVersion} records the version
 *       it read; commit refuses the transaction if the row moved ({@link ConflictException}).</li>
 *   <li><b>Row locks with SKIP LOCKED.</b> {@link Transaction#tryLock} takes a row lock until
 *       commit or abort; a range scan reports rows another open transaction holds, so a
 *       relay can skip them instead of waiting ({@code SELECT ... FOR UPDATE SKIP LOCKED}).</li>
 *   <li><b>Recovery and checkpoints.</b> {@link #crash} drops everything in memory;
 *       {@link #recover} rebuilds the tables from the last checkpoint plus the committed
 *       part of the log.</li>
 *   <li><b>Replication slots.</b> A change data capture reader registers a slot; the log is
 *       never truncated past the oldest slot position.</li>
 * </ul>
 * All methods synchronise on the database, so it is safe to share between the HTTP
 * threads and the relay thread. Tables are ordered maps, so a range scan returns keys in
 * order (the outbox keys are {@code partition:id}, giving per-partition id order).
 *
 * @author Animesh Kumar Dubey
 */
public final class Database {

    private final TimeSource clock;
    private final WriteAheadLog wal = new WriteAheadLog();
    private Map<String, TreeMap<String, Row>> tables = new HashMap<>();
    private Map<String, Long> sequences = new HashMap<>();
    private final Map<String, Long> locks = new HashMap<>();
    private final Map<String, Long> slots = new LinkedHashMap<>();
    private final List<CommitListener> listeners = new CopyOnWriteArrayList<>();
    private Map<String, TreeMap<String, Row>> snapshot = new HashMap<>();
    private Map<String, Long> snapshotSequences = new HashMap<>();
    private long snapshotLsn;
    private long nextTxId = 1;
    private CrashPoint crashAt;
    private boolean crashed;
    private long statements;
    private long scans;
    private long rowsScanned;
    private long rowsWritten;
    private long commits;
    private long conflicts;

    /**
     * Creates an empty database.
     *
     * @param clock the time source (only used by callers that ask for {@link #clock()})
     */
    public Database(TimeSource clock) {
        this.clock = clock;
    }

    /** @return the time source this database was created with */
    public TimeSource clock() {
        return clock;
    }

    /** @return the write-ahead log (read-only use: change data capture, tests) */
    public WriteAheadLog wal() {
        return wal;
    }

    /**
     * Registers a listener for applied changes.
     *
     * @param listener called inside commit, in log order
     */
    public void addListener(CommitListener listener) {
        listeners.add(listener);
    }

    /** @return a new transaction */
    public synchronized Transaction begin() {
        ensureUp();
        return new Transaction(this, nextTxId++);
    }

    /**
     * Arms a simulated crash for the next commit.
     *
     * @param point where the next commit stops
     */
    public synchronized void crashOnNextCommit(CrashPoint point) {
        this.crashAt = point;
    }

    /**
     * Commits a transaction: version checks, WAL records, COMMIT record, apply.
     *
     * @param tx the transaction
     * @throws ConflictException       if a row read with {@code putIfVersion} changed
     * @throws SimulatedCrashException if a crash was armed with {@link #crashOnNextCommit}
     */
    public synchronized void commit(Transaction tx) {
        ensureUp();
        tx.ensureOpen();
        for (Map.Entry<String, Long> check : tx.versionChecks().entrySet()) {
            String[] tk = check.getKey().split("\u0000", 2);
            Row row = table(tk[0]).get(tk[1]);
            long current = row == null ? 0 : row.version();
            if (current != check.getValue()) {
                conflicts++;
                release(tx);
                tx.close();
                throw new ConflictException(tk[0] + "/" + tk[1] + ": read version " + check.getValue()
                        + " but the row is now at version " + current);
            }
        }
        List<Transaction.Op> ops = tx.ops();
        for (Transaction.Op op : ops) {
            wal.append(tx.id(), op.value() == null ? WalRecord.Kind.DELETE : WalRecord.Kind.PUT, op.table(), op.key(),
                    op.value());
        }
        if (crashAt == CrashPoint.AFTER_CHANGES_BEFORE_COMMIT_RECORD) {
            crashAt = null;
            crash();
            throw new SimulatedCrashException("after the changes were logged, before the COMMIT record");
        }
        wal.append(tx.id(), WalRecord.Kind.COMMIT, null, null, null);
        if (crashAt == CrashPoint.AFTER_COMMIT_RECORD_BEFORE_APPLY) {
            crashAt = null;
            crash();
            throw new SimulatedCrashException("after the COMMIT record, before the tables were updated");
        }
        for (Transaction.Op op : ops) {
            apply(op.table(), op.key(), op.value(), true);
        }
        rowsWritten += ops.size();
        statements += ops.size();
        commits++;
        release(tx);
        tx.close();
    }

    /**
     * Abandons a transaction: its writes are dropped and its row locks released.
     *
     * @param tx the transaction
     */
    public synchronized void abort(Transaction tx) {
        release(tx);
        tx.close();
    }

    private void apply(String table, String key, Object value, boolean notify) {
        TreeMap<String, Row> t = table(table);
        Row before = t.get(key);
        if (value == null) {
            t.remove(key);
        } else {
            t.put(key, new Row(value, before == null ? 1 : before.version() + 1));
        }
        if (notify) {
            for (CommitListener l : listeners) {
                l.onChange(table, key, before == null ? null : before.value(), value);
            }
        }
    }

    private void release(Transaction tx) {
        for (String lock : tx.heldLocks()) {
            locks.remove(lock, tx.id());
        }
    }

    TreeMap<String, Row> table(String name) {
        return tables.computeIfAbsent(name, n -> new TreeMap<>());
    }

    // ------------------------------------------------------------- reads and locks

    /**
     * Reads one committed row outside any transaction.
     *
     * @param table table name
     * @param key   row key
     * @return the row value, or null
     */
    public synchronized Object get(String table, String key) {
        ensureUp();
        statements++;
        Row row = table(table).get(key);
        return row == null ? null : row.value();
    }

    synchronized Row readRow(String table, String key) {
        ensureUp();
        statements++;
        return table(table).get(key);
    }

    /**
     * Visits committed rows with keys in {@code [from, to)} in key order.
     *
     * @param table   table name
     * @param from    first key (inclusive)
     * @param to      end key (exclusive)
     * @param txId    the scanning transaction (its own locks do not count as locked)
     * @param visitor returns false to stop
     * @return rows visited
     */
    synchronized int scan(String table, String from, String to, long txId, Transaction.ScanVisitor visitor) {
        ensureUp();
        statements++;
        scans++;
        int visited = 0;
        List<Map.Entry<String, Row>> rows = new ArrayList<>(table(table).subMap(from, to).entrySet());
        for (Map.Entry<String, Row> e : rows) {
            visited++;
            Long holder = locks.get(lockKey(table, e.getKey()));
            boolean lockedByOther = holder != null && holder != txId;
            if (!visitor.visit(e.getKey(), e.getValue().value(), lockedByOther)) {
                break;
            }
        }
        rowsScanned += visited;
        return visited;
    }

    /**
     * Counts committed rows in {@code [from, to)} without visiting them (an index-only
     * count; not charged as rows scanned).
     *
     * @param table table name
     * @param from  first key (inclusive)
     * @param to    end key (exclusive)
     * @return the number of rows
     */
    public synchronized int count(String table, String from, String to) {
        ensureUp();
        return table(table).subMap(from, to).size();
    }

    /**
     * Copies committed rows in {@code [from, to)} (for stats and examples; not counted as load).
     *
     * @param table table name
     * @param from  first key (inclusive)
     * @param to    end key (exclusive)
     * @return key to value, in key order
     */
    public synchronized Map<String, Object> rows(String table, String from, String to) {
        ensureUp();
        Map<String, Object> out = new LinkedHashMap<>();
        table(table).subMap(from, to).forEach((k, r) -> out.put(k, r.value()));
        return out;
    }

    synchronized boolean tryLock(String table, String key, long txId) {
        ensureUp();
        Long holder = locks.putIfAbsent(lockKey(table, key), txId);
        return holder == null || holder == txId;
    }

    static String lockKey(String table, String key) {
        return table + "\u0000" + key;
    }

    /**
     * Hands out the next value of a sequence (logged at once, not rolled back by abort).
     *
     * @param sequence the sequence name
     * @return 1, 2, 3, ...
     */
    public synchronized long nextVal(String sequence) {
        ensureUp();
        long v = sequences.merge(sequence, 1L, Long::sum);
        wal.append(0, WalRecord.Kind.SEQUENCE, sequence, null, v);
        return v;
    }

    // ----------------------------------------------------- crash, recovery, checkpoints

    /** Simulates a process crash: tables, locks and open transactions are lost; the log survives. */
    public synchronized void crash() {
        crashed = true;
        tables = new HashMap<>();
        sequences = new HashMap<>();
        locks.clear();
    }

    /** @return true between {@link #crash} and {@link #recover} */
    public synchronized boolean isCrashed() {
        return crashed;
    }

    /**
     * Rebuilds the tables from the last checkpoint plus every committed transaction in the
     * log after it. Changes without a COMMIT record are ignored.
     *
     * @return the number of committed transactions replayed
     */
    public synchronized int recover() {
        tables = deepCopy(snapshot);
        sequences = new HashMap<>(snapshotSequences);
        Map<Long, List<WalRecord>> open = new HashMap<>();
        int replayed = 0;
        for (WalRecord r : wal.readFrom(Math.max(wal.firstLsn(), snapshotLsn + 1), Integer.MAX_VALUE)) {
            switch (r.kind()) {
                case PUT, DELETE -> open.computeIfAbsent(r.txId(), t -> new ArrayList<>()).add(r);
                case COMMIT -> {
                    for (WalRecord change : open.getOrDefault(r.txId(), List.of())) {
                        apply(change.table(), change.key(), change.value(), false);
                    }
                    open.remove(r.txId());
                    replayed++;
                }
                case SEQUENCE -> sequences.merge(r.table(), (Long) r.value(), Math::max);
            }
        }
        crashed = false;
        for (CommitListener l : listeners) {
            l.onReset();
        }
        return replayed;
    }

    /**
     * Takes a checkpoint (a copy of the tables at the current LSN) and truncates the log
     * before the older of that LSN and the oldest replication slot.
     *
     * @return log records removed
     */
    public synchronized int checkpoint() {
        ensureUp();
        snapshot = deepCopy(tables);
        snapshotSequences = new HashMap<>(sequences);
        snapshotLsn = wal.lastLsn();
        long keepFrom = snapshotLsn + 1;
        for (long slot : slots.values()) {
            keepFrom = Math.min(keepFrom, slot + 1);
        }
        return wal.truncateBefore(keepFrom);
    }

    private static Map<String, TreeMap<String, Row>> deepCopy(Map<String, TreeMap<String, Row>> src) {
        Map<String, TreeMap<String, Row>> out = new HashMap<>();
        src.forEach((k, v) -> out.put(k, new TreeMap<>(v)));
        return out;
    }

    /**
     * Creates a replication slot at the current end of the log (if it does not exist).
     *
     * @param name slot name
     * @return the slot's position: the last LSN its reader has confirmed
     */
    public synchronized long createSlot(String name) {
        return slots.computeIfAbsent(name, n -> wal.lastLsn());
    }

    /**
     * Confirms that a slot's reader has processed everything up to an LSN. Durable: it
     * survives {@link #crash}, like a slot's {@code confirmed_flush_lsn}.
     *
     * @param name slot name
     * @param lsn  last processed LSN (never moves backwards)
     */
    public synchronized void advanceSlot(String name, long lsn) {
        ensureUp();
        slots.merge(name, lsn, Math::max);
    }

    /**
     * @param name slot name
     * @return the slot position
     */
    public synchronized long slotPosition(String name) {
        Long p = slots.get(name);
        if (p == null) {
            throw new IllegalArgumentException("no slot " + name);
        }
        return p;
    }

    /**
     * Log records after an LSN, or after the slot's position if that is further on. One atomic
     * read, so a checkpoint cannot truncate the log between looking up the position and reading.
     *
     * @param name     slot name
     * @param afterLsn the last LSN the caller has already seen
     * @return the records, possibly empty
     */
    public synchronized List<WalRecord> readPastSlot(String name, long afterLsn) {
        return wal.readFrom(Math.max(afterLsn, slotPosition(name)) + 1, Integer.MAX_VALUE);
    }

    /** @return load counters */
    public synchronized DbStats stats() {
        return new DbStats(statements, scans, rowsScanned, rowsWritten, commits, conflicts, wal.size());
    }

    private void ensureUp() {
        if (crashed) {
            throw new SimulatedCrashException("the database is down until recover()");
        }
    }
}
