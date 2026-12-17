package com.tutorials.writepolicies.db;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/**
 * The slow source of truth: an in-memory table of versioned rows with injectable latency
 * and failures.
 *
 * <p><b>Timing model.</b> A read sees the committed state at the moment it runs and then
 * pays its latency on the way back. A write is split in two: {@link #writeLatency()} (or
 * {@link #batchLatency(int)}) samples how long the commit takes, and the caller applies the
 * effect with {@link #write} or {@link #writeBatch} only when that time has passed. That is
 * how a real commit works (the row becomes visible at commit, not when the statement is
 * sent), and it is what lets a slow batch sent first land after a fast batch sent second.
 *
 * <p><b>Conditional writes.</b> By default a write applies only if its version is higher
 * than the stored one ({@code UPDATE ... WHERE version < :v}), so late, repeated or
 * reordered writes are harmless (idempotent). {@link #setConditionalWrites(boolean)} turns
 * that off to show what goes wrong without it.
 *
 * <p><b>Faults.</b> {@link #setDown}, {@link #setFailureRate}, {@link #failNextWrites} and
 * {@link #failNextReads}. Failures are drawn from the seeded random source, so a run with
 * the same seed fails the same calls.
 *
 * @author Animesh Kumar Dubey
 */
public final class Database {

    private final Map<String, Row> rows = new TreeMap<>();
    private final LatencyModel latency;
    private final Random random;
    private boolean conditionalWrites = true;
    private boolean down;
    private double failureRate;
    private int failNextWrites;
    private int failNextReads;
    private long reads;
    private long writeCalls;
    private long rowsWritten;
    private long rowsIgnored;
    private long batches;
    private long failures;
    private long regressions;

    /**
     * Creates an empty database.
     *
     * @param latency how slow it is
     * @param seed    seed for latency jitter and injected failures
     */
    public Database(LatencyModel latency, long seed) {
        this.latency = latency;
        this.random = new Random(seed);
    }

    /** @return the latency model */
    public LatencyModel latency() {
        return latency;
    }

    // ----------------------------------------------------------------- reads

    /**
     * Reads one row.
     *
     * @param key the item id
     * @return the row (version 0 if never written) and the call's cost
     * @throws DbException if the database is down or the call was chosen to fail
     */
    public synchronized Timed<Row> read(String key) {
        if (down) {
            failures++;
            throw new DbException("database unavailable (read " + key + ")", latency.timeoutMicros());
        }
        long cost = latency.sample(latency.readMicros(), random);
        if (failNextReads > 0 || (failureRate > 0 && random.nextDouble() < failureRate)) {
            failNextReads = Math.max(0, failNextReads - 1);
            failures++;
            throw new DbException("injected read failure (" + key + ")", cost);
        }
        reads++;
        return new Timed<>(rows.getOrDefault(key, Row.absent(key)), cost);
    }

    // ---------------------------------------------------------------- writes

    /** @return how long the next single-row commit takes (call {@link #write} after it) */
    public synchronized long writeLatency() {
        return down ? latency.timeoutMicros() : latency.sample(latency.writeMicros(), random);
    }

    /**
     * How long a multi-row commit takes (call {@link #writeBatch} after it).
     *
     * @param rows rows in the batch
     * @return microseconds
     */
    public synchronized long batchLatency(int rows) {
        if (down) {
            return latency.timeoutMicros();
        }
        return latency.sample(latency.batchBaseMicros() + latency.batchPerRowMicros() * rows, random);
    }

    /**
     * Commits one row (the moment it becomes visible).
     *
     * @param key     item id
     * @param value   new value
     * @param version the write's version
     * @return true if applied, false if a newer version was already stored
     * @throws DbException if the commit fails
     */
    public synchronized boolean write(String key, String value, long version) {
        failIfNeeded("write " + key);
        writeCalls++;
        return apply(new Row(key, value, version));
    }

    /**
     * Commits several rows in one transaction (all or nothing).
     *
     * @param batch the rows
     * @return how many rows were applied (the rest were older than what is stored)
     * @throws DbException if the commit fails (no row is applied)
     */
    public synchronized int writeBatch(List<Row> batch) {
        failIfNeeded("batch of " + batch.size());
        writeCalls++;
        batches++;
        int applied = 0;
        for (Row r : batch) {
            if (apply(r)) {
                applied++;
            }
        }
        return applied;
    }

    private void failIfNeeded(String what) {
        if (down) {
            failures++;
            throw new DbException("database unavailable (" + what + ")", 0);
        }
        if (failNextWrites > 0 || (failureRate > 0 && random.nextDouble() < failureRate)) {
            failNextWrites = Math.max(0, failNextWrites - 1);
            failures++;
            throw new DbException("injected write failure (" + what + ")", 0);
        }
    }

    private boolean apply(Row r) {
        Row old = rows.get(r.key());
        long oldVersion = old == null ? 0 : old.version();
        if (conditionalWrites && oldVersion >= r.version()) {
            rowsIgnored++;
            return false;
        }
        if (r.version() < oldVersion) {
            regressions++;
        }
        rows.put(r.key(), r);
        rowsWritten++;
        return true;
    }

    // ------------------------------------------------------- setup and faults

    /**
     * Loads rows with no cost and no counting (the state before a test or a run).
     *
     * @param initial rows to store
     */
    public synchronized void preload(List<Row> initial) {
        for (Row r : initial) {
            rows.put(r.key(), r);
        }
    }

    /**
     * Reads a row with no cost and no counting (for checks, never for the request path).
     *
     * @param key item id
     * @return the stored row, or an absent row
     */
    public synchronized Row peek(String key) {
        return rows.getOrDefault(key, Row.absent(key));
    }

    /** @return every stored row, by key */
    public synchronized Map<String, Row> snapshot() {
        return new TreeMap<>(rows);
    }

    /** @param on true: apply a write only if its version is newer (the default) */
    public synchronized void setConditionalWrites(boolean on) {
        conditionalWrites = on;
    }

    /** @param isDown true: every call fails after the timeout */
    public synchronized void setDown(boolean isDown) {
        down = isDown;
    }

    /** @return true while the database is down */
    public synchronized boolean isDown() {
        return down;
    }

    /** @param rate probability in [0, 1] that a call fails */
    public synchronized void setFailureRate(double rate) {
        if (rate < 0 || rate > 1) {
            throw new IllegalArgumentException("failure rate must be in [0, 1]");
        }
        failureRate = rate;
    }

    /** @param n the next n write commits fail */
    public synchronized void failNextWrites(int n) {
        failNextWrites = n;
    }

    /** @param n the next n reads fail */
    public synchronized void failNextReads(int n) {
        failNextReads = n;
    }

    // ----------------------------------------------------------------- stats

    /** @return reads served */
    public synchronized long reads() {
        return reads;
    }

    /** @return write calls (a batch counts once) */
    public synchronized long writeCalls() {
        return writeCalls;
    }

    /** @return rows changed by writes */
    public synchronized long rowsWritten() {
        return rowsWritten;
    }

    /** @return counters as a map, for /stats and the examples */
    public synchronized Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rows", rows.size());
        m.put("reads", reads);
        m.put("writeCalls", writeCalls);
        m.put("batches", batches);
        m.put("rowsWritten", rowsWritten);
        m.put("rowsIgnoredAsOlder", rowsIgnored);
        m.put("failures", failures);
        m.put("versionRegressions", regressions);
        m.put("down", down);
        return m;
    }
}
