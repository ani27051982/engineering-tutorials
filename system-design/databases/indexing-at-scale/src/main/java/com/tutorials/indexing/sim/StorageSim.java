package com.tutorials.indexing.sim;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.lsm.LsmTree;
import com.tutorials.indexing.metrics.LatencyHistogram;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * B+ tree against LSM tree (levelled and tiered) under the same mixed workload of point reads,
 * range scans and inserts, on a virtual clock with the {@link DiskModel}.
 *
 * <p>The table is modelled as 10 million rows of 100 bytes (16-byte key, 84-byte value) and
 * sampled 1 in 100: 100,000 entries are loaded, and the buffer pool (or block cache) holds 10% of
 * the B+ tree's pages, the same share of memory a 10-million-row table would get from a pool one
 * tenth of its size. Upper tree levels are cached either way, so the disk reads per operation are
 * about those of the full-size table. Its tree has one more level, always in memory, so a lookup
 * there would touch one page more than counted here.
 *
 * @author Animesh Kumar Dubey
 */
public final class StorageSim {

    /**
     * A mix of operations.
     *
     * @param name      label
     * @param pointPct  share of point reads, percent
     * @param rangePct  share of range scans (50 entries), percent
     * @param insertPct share of inserts of new random keys, percent
     */
    public record Workload(String name, int pointPct, int rangePct, int insertPct) {
    }

    /** 70% point reads, 10% range scans, 20% inserts. */
    public static final Workload READ_HEAVY = new Workload("read-heavy", 70, 10, 20);
    /** 15% point reads, 5% range scans, 80% inserts. */
    public static final Workload WRITE_HEAVY = new Workload("write-heavy", 15, 5, 80);

    /** Rows the simulation stands for. */
    public static final long MODELLED_ROWS = 10_000_000;
    /** Entries actually loaded (1 in 100). */
    public static final int SAMPLED_ROWS = 100_000;
    /** Operations per second (Poisson arrivals). */
    public static final int RATE = 12_000;
    /** Simulated seconds. */
    public static final int SECONDS = 4;
    /** Entries per range scan. */
    public static final int RANGE = 50;
    private static final int KEY_BYTES = 16;
    private static final int VALUE_BYTES = 84;

    /**
     * One engine under one workload.
     *
     * @param engine            "B+ tree", "LSM levelled" or "LSM tiered"
     * @param workload          workload name
     * @param ops               operations run
     * @param point             point read latency p50/p95/p99 (ms)
     * @param range             range scan latency p50/p95/p99 (ms)
     * @param insert            insert latency p50/p95/p99 (ms)
     * @param pagesPerPoint     page accesses per point read
     * @param diskReadsPerPoint disk reads per point read (read amplification on the device)
     * @param pagesPerRange     page accesses per range scan
     * @param writeAmplification bytes written to disk per byte inserted (WAL not counted)
     * @param spaceAmplification bytes on disk per byte of live data
     * @param stalls            inserts that waited for background I/O
     * @param backgroundShare   share of the run's time channel 0 spent on background I/O
     */
    public record Result(String engine, String workload, int ops, double[] point, double[] range, double[] insert,
                         double pagesPerPoint, double diskReadsPerPoint, double pagesPerRange,
                         double writeAmplification, double spaceAmplification, long stalls, double backgroundShare) {

        /** @return golden-file data */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("engine", engine);
            m.put("workload", workload);
            m.put("ops", ops);
            m.put("pointMs", List.of(point[0], point[1], point[2]));
            m.put("rangeMs", List.of(range[0], range[1], range[2]));
            m.put("insertMs", List.of(insert[0], insert[1], insert[2]));
            m.put("pagesPerPointRead", pagesPerPoint);
            m.put("diskReadsPerPointRead", diskReadsPerPoint);
            m.put("pagesPerRangeScan", pagesPerRange);
            m.put("writeAmplification", writeAmplification);
            m.put("spaceAmplification", spaceAmplification);
            m.put("writeStalls", stalls);
            m.put("backgroundIoShare", backgroundShare);
            return m;
        }
    }

    private interface Engine {
        void put(Key k, Object v);

        void get(Key k);

        void scan(Key from);

        /** bytes written to disk by this engine so far (data files only) */
        long dataBytesWritten();

        double spaceAmplification();

        /** called every simulated second */
        void tick();

        /** called at the end so every write is on disk */
        void finish();

        boolean sequentialWrites();
    }

    private StorageSim() {
    }

    /** @return the six runs: three engines, two workloads */
    public static List<Result> runAll() {
        List<Result> out = new ArrayList<>();
        for (Workload w : List.of(READ_HEAVY, WRITE_HEAVY)) {
            for (String engine : List.of("B+ tree", "LSM levelled", "LSM tiered")) {
                out.add(run(engine, w, 7));
            }
        }
        return out;
    }

    /**
     * Runs one engine under one workload.
     *
     * @param engineName "B+ tree", "LSM levelled" or "LSM tiered"
     * @param w          the workload
     * @param seed       random seed
     * @return measurements
     */
    public static Result run(String engineName, Workload w, long seed) {
        PageStore store = new PageStore(4096);
        BufferPool pool = new BufferPool(store, 1_000_000);
        SplittableRandom rng = new SplittableRandom(seed);
        List<Key> keys = new ArrayList<>(SAMPLED_ROWS * 2);
        Engine e = engine(engineName, pool);
        for (int i = 0; i < SAMPLED_ROWS; i++) {
            Key k = Key.of(rng.nextLong(), 0);
            keys.add(k);
            e.put(k, i);
        }
        e.finish();
        // The pool holds 10% of the B+ tree's pages for every engine (same memory).
        int btreePages = (int) Math.ceil(SAMPLED_ROWS / (37 * 0.69));
        pool.resize(Math.max(64, btreePages / 10));
        pool.clear();
        for (int i = 0; i < 20_000; i++) {
            e.get(keys.get(rng.nextInt(keys.size()))); // warm the pool
        }
        DiskModel disk = new DiskModel(4, 200_000);
        LatencyHistogram point = Stats.histogram(RATE * SECONDS);
        LatencyHistogram range = Stats.histogram(RATE * SECONDS);
        LatencyHistogram insert = Stats.histogram(RATE * SECONDS);
        long pointPages = 0;
        long pointMisses = 0;
        long points = 0;
        long rangePages = 0;
        long ranges = 0;
        long inserted = 0;
        long writtenBefore = e.dataBytesWritten();
        long lastWrites = store.writes();
        long lastReads = store.reads();
        long lastMisses = pool.misses();
        double background = 0;
        long now = 0;
        long nextTick = 1_000_000;
        long end = SECONDS * 1_000_000L;
        int ops = 0;
        while (true) {
            now += (long) Math.ceil(Stats.exp(rng, 1_000_000.0 / RATE));
            if (now >= end) {
                break;
            }
            while (now >= nextTick) {
                e.tick();
                nextTick += 1_000_000;
            }
            disk.drainTo(now);
            int dice = rng.nextInt(100);
            long stall = 0;
            BufferPool.Snapshot before = pool.snapshot();
            int kind;
            if (dice < w.pointPct()) {
                kind = 0;
                e.get(keys.get(rng.nextInt(keys.size())));
            } else if (dice < w.pointPct() + w.rangePct()) {
                kind = 1;
                e.scan(keys.get(rng.nextInt(keys.size())));
            } else {
                kind = 2;
                stall = disk.stall(now);
                Key k = Key.of(rng.nextLong(), 0);
                keys.add(k);
                e.put(k, ops);
                inserted++;
            }
            BufferPool.Snapshot d = pool.snapshot().minus(before);
            // Background I/O caused by this operation (or by the last tick): writes, and reads that
            // bypassed the pool (compaction inputs).
            long writes = store.writes() - lastWrites;
            long bypassReads = (store.reads() - lastReads) - (pool.misses() - lastMisses);
            double bg = writes * (e.sequentialWrites() ? DiskModel.SEQ_PAGE_MICROS : DiskModel.RANDOM_WRITE_MICROS)
                    + bypassReads * DiskModel.SEQ_PAGE_MICROS;
            disk.background(bg);
            background += bg;
            lastWrites = store.writes();
            lastReads = store.reads();
            lastMisses = pool.misses();
            long cpu = DiskModel.CPU_PER_OP_MICROS + d.logical() * DiskModel.CPU_PER_PAGE_MICROS;
            long start = now + stall + cpu;
            long read = disk.read(start, d.misses());
            long done = kind == 2 ? disk.commit(read) : read;
            long latency = done - now;
            switch (kind) {
                case 0 -> {
                    point.record(latency);
                    pointPages += d.logical();
                    pointMisses += d.misses();
                    points++;
                }
                case 1 -> {
                    range.record(latency);
                    rangePages += d.logical();
                    ranges++;
                }
                default -> insert.record(latency);
            }
            ops++;
        }
        e.finish();
        long written = e.dataBytesWritten() - writtenBefore;
        double wa = Stats.round((double) written / (inserted * (double) (KEY_BYTES + VALUE_BYTES)), 2);
        return new Result(engineName, w.name(), ops, pct(point), pct(range), pct(insert),
                Stats.round((double) pointPages / Math.max(1, points), 2),
                Stats.round((double) pointMisses / Math.max(1, points), 2),
                Stats.round((double) rangePages / Math.max(1, ranges), 2), wa,
                Stats.round(e.spaceAmplification(), 2), disk.stalls(), Stats.round(background / end, 3));
    }

    private static double[] pct(LatencyHistogram h) {
        return new double[] {Stats.ms(h, 0.5), Stats.ms(h, 0.95), Stats.ms(h, 0.99)};
    }

    private static Engine engine(String name, BufferPool pool) {
        PageStore store = pool.store();
        if (name.equals("B+ tree")) {
            BPlusTree t = new BPlusTree(BPlusTree.Config.of("btree", KEY_BYTES, VALUE_BYTES), pool);
            return new Engine() {
                public void put(Key k, Object v) {
                    t.put(k, v);
                }

                public void get(Key k) {
                    t.get(k);
                }

                public void scan(Key from) {
                    t.scan(from, null, RANGE, (k, v) -> true);
                }

                public long dataBytesWritten() {
                    return store.file("btree").writes() * store.pageSize();
                }

                public double spaceAmplification() {
                    BPlusTree.Stats s = t.stats();
                    return (double) s.bytes() / (s.entries() * (double) (KEY_BYTES + VALUE_BYTES));
                }

                public void tick() {
                    pool.checkpoint();
                }

                public void finish() {
                    pool.checkpoint();
                }

                public boolean sequentialWrites() {
                    return false;
                }
            };
        }
        int memtable = 1_000;
        LsmTree.Config cfg = name.equals("LSM levelled")
                ? LsmTree.Config.leveled("lsm", KEY_BYTES, VALUE_BYTES, memtable)
                : LsmTree.Config.tiered("lsm", KEY_BYTES, VALUE_BYTES, memtable);
        LsmTree t = new LsmTree(cfg, pool);
        Key max = Key.upperBound(2);
        return new Engine() {
            public void put(Key k, Object v) {
                t.put(k, v);
            }

            public void get(Key k) {
                t.get(k);
            }

            public void scan(Key from) {
                t.scan(from, max, RANGE, (k, v) -> true);
            }

            public long dataBytesWritten() {
                LsmTree.Stats s = t.stats();
                return s.flushedBytes() + s.compactedBytes();
            }

            public double spaceAmplification() {
                return t.stats().spaceAmplification();
            }

            public void tick() {
            }

            public void finish() {
                t.flush();
            }

            public boolean sequentialWrites() {
                return true;
            }
        };
    }
}
