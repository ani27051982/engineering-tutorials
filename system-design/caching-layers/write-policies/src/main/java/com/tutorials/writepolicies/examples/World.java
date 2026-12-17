package com.tutorials.writepolicies.examples;

import com.tutorials.writepolicies.cache.CacheCluster;
import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.consistency.ConsistencyChecker;
import com.tutorials.writepolicies.db.Database;
import com.tutorials.writepolicies.db.LatencyModel;
import com.tutorials.writepolicies.db.Row;
import com.tutorials.writepolicies.policy.CacheSystem;
import com.tutorials.writepolicies.policy.Operation;
import com.tutorials.writepolicies.policy.Outcome;
import com.tutorials.writepolicies.policy.Policy;
import com.tutorials.writepolicies.policy.Runner;
import com.tutorials.writepolicies.policy.Settings;
import com.tutorials.writepolicies.support.VirtualClock;
import java.util.ArrayList;
import java.util.List;

/**
 * A small deployment on a virtual clock for the worked examples and the tests: a database
 * with fixed latency (2 ms reads, 4 ms writes, no jitter) preloaded with items at version 0,
 * a cache cluster and a policy, plus a consistency checker that sees every operation run
 * through {@link #read} and {@link #write}.
 *
 * @author Animesh Kumar Dubey
 */
public final class World {

    /** The clock (starts at 1 s). */
    public final VirtualClock clock = new VirtualClock();
    /** The database. */
    public final Database db;
    /** The deployment. */
    public final CacheSystem sys;
    /** Runs one operation to completion on the clock. */
    public final Runner runner;
    /** Stale reads and lost writes. */
    public final ConsistencyChecker checker = new ConsistencyChecker(true);

    /**
     * Creates the world.
     *
     * @param policy   the policy
     * @param settings cache knobs
     * @param nodes    cache nodes
     * @param capacity entries per node
     * @param items    items preloaded as {@code item-1..item-n} with value {@code v0}
     */
    public World(Policy policy, Settings settings, int nodes, int capacity, int items) {
        this(policy, settings, nodes, capacity, items, LatencyModel.fixed());
    }

    /**
     * Creates the world with a given database latency.
     *
     * @param policy   the policy
     * @param settings cache knobs
     * @param nodes    cache nodes
     * @param capacity entries per node
     * @param items    items preloaded
     * @param latency  database latency
     */
    public World(Policy policy, Settings settings, int nodes, int capacity, int items, LatencyModel latency) {
        db = new Database(latency, 42);
        List<Row> rows = new ArrayList<>();
        for (int i = 1; i <= items; i++) {
            rows.add(new Row("item-" + i, "v0", 0));
        }
        db.preload(rows);
        sys = new CacheSystem(policy, settings, db, CacheCluster.of(nodes, capacity, 100));
        runner = Runner.virtual(clock);
    }

    /** @return default settings with a 1 s write-back flush interval */
    public static Settings settings() {
        Settings s = new Settings();
        s.flushIntervalMicros = 1_000_000;
        return s;
    }

    /**
     * Reads a key to completion, checking staleness.
     *
     * @param key item id
     * @return outcome and latency
     */
    public Runner.Result read(String key) {
        long expected = checker.expectedAtLeast(key);
        Runner.Result r = runner.run(sys.read(key));
        if (r.outcome().ok()) {
            checker.read(key, expected, r.outcome().version());
        }
        return r;
    }

    /**
     * Writes a key to completion, recording the acknowledgement.
     *
     * @param key   item id
     * @param value value
     * @return outcome and latency
     */
    public Runner.Result write(String key, String value) {
        Runner.Result r = runner.run(sys.write(key, value));
        if (r.outcome().ok()) {
            checker.acked(key, r.outcome().version());
        }
        return r;
    }

    /**
     * Records an operation that a scenario stepped by hand.
     *
     * @param op       the finished operation
     * @param expected for a read: {@link ConsistencyChecker#expectedAtLeast} at its start
     */
    public void record(Operation op, long expected) {
        Outcome o = op.outcome();
        if (!o.ok()) {
            return;
        }
        if (op.kind() == Operation.Kind.READ) {
            checker.read(op.key(), expected, o.version());
        } else {
            checker.acked(op.key(), o.version());
        }
    }

    /**
     * Runs the background work that is due now (flushes, refreshes, invalidation retries),
     * one operation after another.
     *
     * @return operations run
     */
    public int pump() {
        List<Operation> ops = sys.background(clock.micros());
        for (Operation op : ops) {
            runner.run(op);
        }
        return ops.size();
    }

    /**
     * Moves the clock and runs background work every 5 ms on the way.
     *
     * @param ms milliseconds
     */
    public void advanceAndPump(long ms) {
        long end = clock.micros() + ms * 1_000;
        while (clock.micros() < end) {
            pump();
            long next = Math.min(end, clock.micros() + 5_000);
            if (next > clock.micros()) {
                clock.set(next);
            }
        }
        pump();
    }

    /**
     * @param key item id
     * @return the node that owns it
     */
    public CacheNode owner(String key) {
        return sys.cluster().owner(key);
    }

    /**
     * @param micros a latency
     * @return milliseconds, two decimals
     */
    public static double ms(long micros) {
        return Math.round(micros / 10.0) / 100.0;
    }
}
