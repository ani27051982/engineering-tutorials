package com.tutorials.writepolicies.sim;

import com.tutorials.writepolicies.cache.CacheCluster;
import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.consistency.ConsistencyChecker;
import com.tutorials.writepolicies.db.Database;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.db.LatencyModel;
import com.tutorials.writepolicies.db.Row;
import com.tutorials.writepolicies.metrics.LatencyHistogram;
import com.tutorials.writepolicies.policy.CacheSystem;
import com.tutorials.writepolicies.policy.Operation;
import com.tutorials.writepolicies.policy.Outcome;
import com.tutorials.writepolicies.policy.Policy;
import com.tutorials.writepolicies.policy.Settings;
import com.tutorials.writepolicies.support.Zipf;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A discrete-event simulation on a virtual clock that drives the real policy code.
 *
 * <p>Each request is an {@link Operation}; the loop runs one step, then schedules the next
 * step after the cost that step returned. Thousands of requests are in flight at once and
 * their steps interleave exactly as round trips interleave in production, so the races
 * (a slow reader filling the cache after a writer invalidated it) happen by themselves,
 * at the rate the latency tail makes them happen. Background work (write-back flushes,
 * refresh-ahead reloads, invalidation retries) is polled every 5 ms and runs the same way.
 * Same seed, same numbers, on every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class Simulation {

    /** Background work is polled this often. */
    static final long TICK_MICROS = 5_000;
    /** A node change the database refused is tried again after this long. */
    static final long RETRY_MICROS = 100_000;
    /** The run starts at 1 s on the virtual clock. */
    static final long START = 1_000_000;

    private record Event(long at, long seq, Runnable action) {
    }

    private final PriorityQueue<Event> events = new PriorityQueue<>(
            (a, b) -> a.at() != b.at() ? Long.compare(a.at(), b.at()) : Long.compare(a.seq(), b.seq()));
    private long seq;
    private long now = START;

    private final Workload workload;
    private final Faults faults;
    private final CacheSystem system;
    private final ConsistencyChecker checker = new ConsistencyChecker(true);
    private final LatencyHistogram readLatency = new LatencyHistogram(1 << 20);
    private final LatencyHistogram writeLatency = new LatencyHistogram(1 << 20);
    private final Random random;
    private final Zipf zipf;
    private long running;
    private long reads;
    private long writes;
    private long errors;
    private long rejected;

    private Simulation(Policy policy, Workload workload, Faults faults, Settings settings, LatencyModel latency,
                       int nodes, int capacityPerNode) {
        this.workload = workload;
        this.faults = faults;
        this.random = new Random(workload.seed());
        this.zipf = new Zipf(workload.keys(), workload.zipfS(), new Random(workload.seed() * 31 + 1));
        Database db = new Database(latency, workload.seed() * 17 + 3);
        List<Row> initial = new ArrayList<>();
        for (int k = 1; k <= workload.keys(); k++) {
            initial.add(new Row("item-" + k, "v0", 0));
        }
        db.preload(initial);
        db.setFailureRate(faults.dbFailureRate());
        this.system = new CacheSystem(policy, settings, db, CacheCluster.of(nodes, capacityPerNode, 100));
    }

    /** @return the settings the load test uses */
    public static Settings settings() {
        Settings s = new Settings();
        s.ttlMicros = 3_000_000;
        s.tombstoneTtlMicros = 10_000_000;
        s.flushIntervalMicros = 1_000_000;
        s.flushBatch = 200;
        s.maxDirty = 5_000;
        return s;
    }

    /**
     * Runs one configuration with the standard cluster (4 nodes, 2,000 entries each) and
     * database latency.
     *
     * @param policy   the policy
     * @param workload the workload
     * @param faults   the failures
     * @return the numbers
     */
    public static SimResult run(Policy policy, Workload workload, Faults faults) {
        return run(policy, workload, faults, settings(), LatencyModel.standard(), 4, 2_000);
    }

    /**
     * Runs one configuration.
     *
     * @param policy          the policy
     * @param workload        the workload
     * @param faults          the failures
     * @param settings        cache knobs
     * @param latency         database latency model
     * @param nodes           cache nodes
     * @param capacityPerNode entries per node
     * @return the numbers
     */
    public static SimResult run(Policy policy, Workload workload, Faults faults, Settings settings,
                                LatencyModel latency, int nodes, int capacityPerNode) {
        return new Simulation(policy, workload, faults, settings, latency, nodes, capacityPerNode).execute();
    }

    /** @return the policies in the load test, in table order */
    public static List<Policy> policies() {
        return List.of(Policy.CACHE_ASIDE, Policy.CACHE_ASIDE_LEASES, Policy.READ_THROUGH, Policy.WRITE_THROUGH,
                Policy.REFRESH_AHEAD, Policy.WRITE_BACK, Policy.WRITE_BACK_WAL, Policy.WRITE_BACK_REPLICATED);
    }

    /** @return every policy under both workloads with the standard faults */
    public static List<SimResult> runAll() {
        List<SimResult> out = new ArrayList<>();
        for (Workload w : List.of(Workload.readHeavy(), Workload.writeHeavyHotKeys())) {
            for (Policy p : policies()) {
                out.add(run(p, w, Faults.standard()));
            }
        }
        return out;
    }

    private void at(long t, Runnable action) {
        events.add(new Event(t, seq++, action));
    }

    private SimResult execute() {
        long end = START + workload.durationMicros();
        at(START, this::arrival);
        at(START, this::tick);
        if (faults.node() != null) {
            at(START + faults.crashAtMicros(), () -> system.crashNode(faults.node()));
            // Detected, then restarted, each repeated while the database refuses the rows it must save.
            nodeChange(START + faults.crashAtMicros() + faults.detectAfterMicros(),
                    () -> system.detectFailure(faults.node(), now),
                    () -> nodeChange(START + faults.restartAtMicros(),
                            () -> system.restartNode(faults.node(), now), () -> { }));
        }
        // After the last arrival the database stops failing, so the system can drain.
        at(end, () -> system.db().setFailureRate(0));
        long hardStop = end + 30_000_000;
        while (!events.isEmpty()) {
            Event e = events.poll();
            now = e.at();
            if (now > hardStop) {
                break;
            }
            e.action().run();
            if (now >= end && running == 0 && system.dirtyEntries() == 0 && system.pendingInvalidations() == 0
                    && onlyTicksLeft()) {
                break;
            }
        }
        return result();
    }

    private boolean onlyTicksLeft() {
        return events.size() <= 1;
    }

    private void nodeChange(long t, Runnable change, Runnable then) {
        at(Math.max(t, now), () -> {
            try {
                change.run();
            } catch (DbException e) {
                nodeChange(now + RETRY_MICROS, change, then);
                return;
            }
            then.run();
        });
    }

    private void arrival() {
        if (now >= START + workload.durationMicros()) {
            return;
        }
        String key = "item-" + zipf.next();
        boolean read = random.nextDouble() < workload.readFraction();
        Operation op = read ? system.read(key) : system.write(key, "w" + seq);
        long expected = read ? checker.expectedAtLeast(key) : 0;
        long start = now;
        running++;
        at(now, () -> step(op, start, expected, true));
        double gap = -Math.log(1 - random.nextDouble()) / workload.ratePerSec() * 1_000_000;
        at(now + Math.max(1, Math.round(gap)), this::arrival);
    }

    private void tick() {
        for (Operation op : system.background(now)) {
            running++;
            at(now, () -> step(op, now, 0, false));
        }
        at(now + TICK_MICROS, this::tick);
    }

    private void step(Operation op, long start, long expected, boolean request) {
        long cost = op.step(now);
        if (!op.done()) {
            at(now + cost, () -> step(op, start, expected, request));
            return;
        }
        at(now + cost, () -> complete(op, start, expected, request));
    }

    private void complete(Operation op, long start, long expected, boolean request) {
        running--;
        if (!request) {
            return;
        }
        Outcome o = op.outcome();
        long latency = now - start;
        if (op.kind() == Operation.Kind.READ) {
            reads++;
            readLatency.record(latency);
            if (o.ok()) {
                checker.read(op.key(), expected, o.version());
            } else {
                errors++;
            }
        } else {
            writes++;
            writeLatency.record(latency);
            if (o.ok()) {
                checker.acked(op.key(), o.version());
            } else if (o.backPressure()) {
                rejected++;
            } else {
                errors++;
            }
        }
    }

    private SimResult result() {
        double seconds = workload.durationMicros() / 1e6;
        long hits = system.stats().cacheHits.get();
        long okReads = checker.reads();
        long staleSets = 0;
        for (CacheNode n : system.cluster().nodes()) {
            staleSets += n.staleSetsRejected();
        }
        return new SimResult(system.policy().id(), workload.name(), reads, writes,
                ms(readLatency.percentileMicros(0.50)), ms(readLatency.percentileMicros(0.95)),
                ms(readLatency.percentileMicros(0.99)), ms(writeLatency.percentileMicros(0.50)),
                ms(writeLatency.percentileMicros(0.95)), ms(writeLatency.percentileMicros(0.99)),
                round(okReads == 0 ? 0 : (double) hits / okReads, 4),
                round(system.db().reads() / seconds, 1), round(system.db().writeCalls() / seconds, 1),
                round(system.db().rowsWritten() / seconds, 1), checker.ackedWrites(), checker.staleReads(),
                checker.lostWriteCount(system.db()), errors, rejected, system.stats().waits.get(), staleSets);
    }

    private static double ms(long micros) {
        return round(micros / 1000.0, 2);
    }

    private static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }

    /**
     * The golden-file form of a list of results.
     *
     * @param results results of {@link #runAll()}
     * @return a JSON-ready map
     */
    public static Map<String, Object> toGolden(List<SimResult> results) {
        Map<String, Object> m = new LinkedHashMap<>();
        Settings s = settings();
        LatencyModel l = LatencyModel.standard();
        Faults f = Faults.standard();
        Map<String, Object> setup = new LinkedHashMap<>();
        setup.put("cacheNodes", 4);
        setup.put("entriesPerNode", 2_000);
        setup.put("vnodesPerNode", 100);
        setup.put("ttlMs", s.ttlMicros / 1000);
        setup.put("cacheRttMs", s.cacheRttMicros / 1000.0);
        setup.put("dbReadMs", l.readMicros() / 1000.0);
        setup.put("dbWriteMs", l.writeMicros() / 1000.0);
        setup.put("dbTailProbability", l.tailProbability());
        setup.put("dbTailMultiplier", l.tailMultiplier());
        setup.put("flushIntervalMs", s.flushIntervalMicros / 1000);
        setup.put("flushBatch", s.flushBatch);
        setup.put("walAppendMs", s.walAppendMicros / 1000.0);
        setup.put("crash", f.node() + " crashes at " + f.crashAtMicros() / 1_000_000.0 + " s, detected "
                + f.detectAfterMicros() / 1000 + " ms later, restarts at " + f.restartAtMicros() / 1_000_000.0 + " s");
        setup.put("dbFailureRate", f.dbFailureRate());
        m.put("setup", setup);
        List<Object> workloads = new ArrayList<>();
        for (Workload w : List.of(Workload.readHeavy(), Workload.writeHeavyHotKeys())) {
            Map<String, Object> wm = new LinkedHashMap<>();
            wm.put("name", w.name());
            wm.put("ratePerSec", w.ratePerSec());
            wm.put("readFraction", w.readFraction());
            wm.put("keys", w.keys());
            wm.put("zipfS", w.zipfS());
            wm.put("durationS", w.durationMicros() / 1_000_000);
            workloads.add(wm);
        }
        m.put("workloads", workloads);
        List<Object> rows = new ArrayList<>();
        for (SimResult r : results) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("policy", r.policy());
            row.put("workload", r.workload());
            row.put("reads", r.reads());
            row.put("writes", r.writes());
            row.put("readP50Ms", r.readP50());
            row.put("readP95Ms", r.readP95());
            row.put("readP99Ms", r.readP99());
            row.put("writeP50Ms", r.writeP50());
            row.put("writeP95Ms", r.writeP95());
            row.put("writeP99Ms", r.writeP99());
            row.put("hitRatio", r.hitRatio());
            row.put("dbReadsPerSec", r.dbReadsPerSec());
            row.put("dbWritesPerSec", r.dbWritesPerSec());
            row.put("dbRowsPerSec", r.dbRowsPerSec());
            row.put("writesAcked", r.writesAcked());
            row.put("staleReads", r.staleReads());
            row.put("lostWrites", r.lostWrites());
            row.put("errors", r.errors());
            row.put("rejected", r.rejected());
            row.put("waits", r.waits());
            row.put("staleSetsRejected", r.staleSetsRejected());
            rows.add(row);
        }
        m.put("results", rows);
        return m;
    }
}
