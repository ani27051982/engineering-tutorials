package com.tutorials.indexing.examples;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.lsm.BloomFilter;
import com.tutorials.indexing.lsm.LsmTree;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Example 1: the two index structures, page by page. A B+ tree (splits, the append rule, fill
 * factor, range scans, merges) and an LSM tree (memtable, SSTables, levelled vs tiered compaction,
 * Bloom filters, the write-ahead log), then both under the same workload with read, write and
 * space amplification measured.
 *
 * <p>Pages are 4 KiB; an entry is a 16-byte key and an 84-byte value (100 bytes, like an index
 * entry with a few included columns), so a leaf holds 37 entries and an inner page 126 children.
 *
 * @author Animesh Kumar Dubey
 */
final class StorageExamples {

    static final int KEY = 16;
    static final int VALUE = 84;

    private StorageExamples() {
    }

    static Object btreeVsLsm() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bplusTree", bplusTree());
        m.put("lsmTree", lsmTree());
        m.put("bloomFilters", bloom());
        m.put("walCrash", wal());
        m.put("sameWorkload", sameWorkload());
        return m;
    }

    private static BufferPool pool(int pages) {
        return new BufferPool(new PageStore(4096), pages);
    }

    private static Map<String, Object> shape(BPlusTree t) {
        BPlusTree.Stats s = t.stats();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("entries", s.entries());
        m.put("height", s.height());
        m.put("leafPages", s.leafPages());
        m.put("innerPages", s.innerPages());
        m.put("leafFill", round(s.leafFill(), 3));
        m.put("splits", s.splits());
        m.put("merges", s.merges());
        return m;
    }

    private static Object bplusTree() {
        Map<String, Object> m = new LinkedHashMap<>();
        BPlusTree probe = new BPlusTree(BPlusTree.Config.of("probe", KEY, VALUE), pool(16));
        m.put("leafCapacity", probe.stats().leafCapacity());
        m.put("fanout", probe.stats().fanout());

        // 100,000 inserts: increasing keys with and without the append rule, then random keys.
        Map<String, Object> inserts = new LinkedHashMap<>();
        BPlusTree seqAppend = new BPlusTree(BPlusTree.Config.of("a", KEY, VALUE), pool(1 << 20));
        BPlusTree seqHalf = new BPlusTree(BPlusTree.Config.of("b", KEY, VALUE).withAppendSplit(false), pool(1 << 20));
        BPlusTree random = new BPlusTree(BPlusTree.Config.of("c", KEY, VALUE), pool(1 << 20));
        SplittableRandom rng = new SplittableRandom(1);
        for (int i = 0; i < 100_000; i++) {
            seqAppend.put(Key.of(i), i);
            seqHalf.put(Key.of(i), i);
            random.put(Key.of(rng.nextLong()), i);
        }
        inserts.put("increasingKeysAppendSplit", shape(seqAppend));
        inserts.put("increasingKeysHalfSplit", shape(seqHalf));
        inserts.put("randomKeys", shape(random));
        m.put("insert100k", inserts);

        // Fill factor: bulk load 100,000 keys, then 20,000 random inserts into the gaps.
        List<Object> ff = new ArrayList<>();
        List<Key> keys = new ArrayList<>();
        List<Object> vals = new ArrayList<>();
        for (int i = 0; i < 100_000; i++) {
            keys.add(Key.of(i * 10L));
            vals.add(i);
        }
        for (double f : new double[] {1.0, 0.9, 0.7}) {
            BPlusTree t = new BPlusTree(BPlusTree.Config.of("ff", KEY, VALUE).withFillFactor(f), pool(1 << 20));
            t.bulkLoad(keys, vals);
            long leafAfterLoad = t.stats().leafPages();
            SplittableRandom r = new SplittableRandom(2);
            for (int i = 0; i < 20_000; i++) {
                t.put(Key.of(r.nextLong(1_000_000)), i);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("fillFactor", f);
            row.put("leafPagesAfterLoad", leafAfterLoad);
            row.put("splitsDuring20kInserts", t.stats().splits());
            row.put("leafPagesAfter", t.stats().leafPages());
            row.put("leafFillAfter", round(t.stats().leafFill(), 3));
            ff.add(row);
        }
        m.put("fillFactor", ff);

        // Range scans and point lookups on the random-key tree, counting page accesses.
        BufferPool p = pool(64);
        BPlusTree t = new BPlusTree(BPlusTree.Config.of("scan", KEY, VALUE), p);
        for (int i = 0; i < 100_000; i++) {
            t.put(Key.of(Long.reverse(i)), i); // keys spread like random, but known
        }
        Map<String, Object> reads = new LinkedHashMap<>();
        BufferPool.Snapshot before = p.snapshot();
        t.get(Key.of(Long.reverse(4242)));
        reads.put("pointLookupPages", p.snapshot().minus(before).logical());
        for (int n : new int[] {10, 100, 1_000, 10_000}) {
            before = p.snapshot();
            int got = t.scan(Key.of(Long.MIN_VALUE / 2), null, n, (k, v) -> true);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rows", got);
            row.put("pages", p.snapshot().minus(before).logical());
            reads.put("rangeScan" + n, row);
        }
        m.put("reads", reads);

        // Deleting 90% of 100,000 random keys: PostgreSQL-like (only empty pages leave) vs merging
        // pages under 40% full (InnoDB's MERGE_THRESHOLD is 50% by default).
        List<Object> del = new ArrayList<>();
        for (double threshold : new double[] {0.0, 0.4}) {
            BPlusTree d = new BPlusTree(BPlusTree.Config.of("del", KEY, VALUE).withMergeThreshold(threshold),
                    pool(1 << 20));
            for (int i = 0; i < 100_000; i++) {
                d.put(Key.of(i * 7919L % 100_003), i);
            }
            SplittableRandom r = new SplittableRandom(3);
            int deleted = 0;
            for (int i = 0; i < 100_000; i++) {
                if (r.nextInt(10) != 0 && d.remove(Key.of(i * 7919L % 100_003))) {
                    deleted++;
                }
            }
            Map<String, Object> row = new LinkedHashMap<>(shape(d));
            row.put("mergeThreshold", threshold);
            row.put("deleted", deleted);
            del.add(row);
        }
        m.put("delete90Percent", del);
        return m;
    }

    private static Map<String, Object> lsmShape(LsmTree t) {
        LsmTree.Stats s = t.stats();
        Map<String, Object> m = new LinkedHashMap<>();
        List<Object> levels = new ArrayList<>();
        for (int i = 0; i < s.levels().size(); i++) {
            List<Long> l = s.levels().get(i);
            Map<String, Object> level = new LinkedHashMap<>();
            level.put("level", i);
            level.put("tables", l.get(0));
            level.put("entries", l.get(1));
            levels.add(level);
        }
        m.put("levels", levels);
        m.put("compactions", s.compactions());
        m.put("writeAmplification", round(s.writeAmplification(), 2));
        m.put("spaceAmplification", round(s.spaceAmplification(), 2));
        m.put("bloomBytes", s.bloomBytes());
        return m;
    }

    private static Object lsmTree() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (LsmTree.Compaction c : LsmTree.Compaction.values()) {
            BufferPool p = pool(256);
            LsmTree.Config cfg = c == LsmTree.Compaction.LEVELED
                    ? LsmTree.Config.leveled("lsm", KEY, VALUE, 1_000)
                    : LsmTree.Config.tiered("lsm", KEY, VALUE, 1_000);
            LsmTree t = new LsmTree(cfg, p);
            SplittableRandom r = new SplittableRandom(4);
            // 100,000 writes of 50,000 possible keys (57% are overwrites), then 10,000 deletes.
            for (int i = 0; i < 100_000; i++) {
                t.put(Key.of(r.nextLong(50_000)), i);
            }
            for (int i = 0; i < 10_000; i++) {
                t.delete(Key.of(r.nextLong(50_000)));
            }
            t.flush();
            Map<String, Object> row = lsmShape(t);
            row.put("liveKeys", t.liveEntries());
            long probesBefore = t.stats().tablesProbed();
            long lookupsBefore = t.stats().lookups();
            BufferPool.Snapshot before = p.snapshot();
            for (int i = 0; i < 10_000; i++) {
                t.get(Key.of(r.nextLong(100_000))); // half the keys were never written
            }
            BufferPool.Snapshot d = p.snapshot().minus(before);
            LsmTree.Stats s = t.stats();
            row.put("pagesPerGet", round(d.logical() / 10_000.0, 2));
            row.put("sstablesReadPerGet",
                    round((s.tablesProbed() - probesBefore) / (double) (s.lookups() - lookupsBefore), 2));
            before = p.snapshot();
            for (int i = 0; i < 100; i++) {
                t.scan(Key.of(r.nextLong(50_000)), Key.upperBound(1), 100, (k, v) -> true);
            }
            row.put("pagesPerScanOf100", round(p.snapshot().minus(before).logical() / 100.0, 2));
            m.put(c == LsmTree.Compaction.LEVELED ? "levelled" : "tiered", row);
        }
        return m;
    }

    private static Object bloom() {
        List<Object> out = new ArrayList<>();
        for (int bits : new int[] {5, 10, 16}) {
            BloomFilter f = new BloomFilter(100_000, bits);
            for (int i = 0; i < 100_000; i++) {
                f.add(Key.of(i));
            }
            int fp = 0;
            for (int i = 0; i < 100_000; i++) {
                if (f.mightContain(Key.of(1_000_000 + i))) {
                    fp++;
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("bitsPerKey", bits);
            row.put("hashFunctions", f.hashes());
            row.put("bytesPerMillionKeys", (long) bits * 1_000_000 / 8);
            row.put("falsePositiveRateMeasured", round(fp / 100_000.0, 4));
            row.put("falsePositiveRateTheory", round(BloomFilter.expectedFalsePositiveRate(bits), 4));
            out.add(row);
        }
        return out;
    }

    private static Object wal() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (boolean on : new boolean[] {true, false}) {
            LsmTree t = new LsmTree(LsmTree.Config.leveled("w", KEY, VALUE, 1_000).withWal(on), pool(64));
            for (int i = 0; i < 2_500; i++) {
                t.put(Key.of(i), i);
            }
            int lost = t.crash();
            int found = 0;
            for (int i = 0; i < 2_500; i++) {
                if (t.get(Key.of(i)) != null) {
                    found++;
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("acknowledgedWrites", 2_500);
            row.put("lostInCrash", lost);
            row.put("readableAfterRestart", found);
            m.put(on ? "withWal" : "withoutWal", row);
        }
        return m;
    }

    /** One workload, three engines: read, write and space amplification side by side. */
    private static Object sameWorkload() {
        List<Object> out = new ArrayList<>();
        for (String engine : List.of("B+ tree", "LSM levelled", "LSM tiered")) {
            PageStore store = new PageStore(4096);
            BufferPool p = new BufferPool(store, 1 << 20);
            BPlusTree bt = null;
            LsmTree lsm = null;
            if (engine.equals("B+ tree")) {
                bt = new BPlusTree(BPlusTree.Config.of("e", KEY, VALUE), p);
            } else {
                lsm = new LsmTree(engine.equals("LSM levelled") ? LsmTree.Config.leveled("e", KEY, VALUE, 1_000)
                        : LsmTree.Config.tiered("e", KEY, VALUE, 1_000), p);
            }
            SplittableRandom r = new SplittableRandom(5);
            long userBytes = 0;
            // 60,000 writes of 40,000 possible keys (48% are updates); a checkpoint every 1,000 writes
            for (int i = 0; i < 60_000; i++) {
                Key k = Key.of(Long.reverse(r.nextLong(40_000)));
                if (bt != null) {
                    bt.put(k, i);
                    if (i % 1_000 == 999) {
                        p.checkpoint();
                    }
                } else {
                    lsm.put(k, i);
                }
                userBytes += KEY + VALUE;
            }
            if (bt != null) {
                p.checkpoint();
            } else {
                lsm.flush();
            }
            long written = bt != null ? store.file("e").writes() * 4096L
                    : lsm.stats().flushedBytes() + lsm.stats().compactedBytes();
            p.resize(64);
            p.clear();
            BufferPool.Snapshot before = p.snapshot();
            for (int i = 0; i < 10_000; i++) {
                Key k = Key.of(Long.reverse(r.nextLong(40_000)));
                if (bt != null) {
                    bt.get(k);
                } else {
                    lsm.get(k);
                }
            }
            BufferPool.Snapshot gets = p.snapshot().minus(before);
            before = p.snapshot();
            for (int i = 0; i < 200; i++) {
                Key from = Key.of(r.nextLong());
                if (bt != null) {
                    bt.scan(from, null, 50, (k, v) -> true);
                } else {
                    lsm.scan(from, Key.upperBound(1), 50, (k, v) -> true);
                }
            }
            BufferPool.Snapshot scans = p.snapshot().minus(before);
            double space = bt != null ? bt.stats().bytes() / (bt.stats().entries() * (double) (KEY + VALUE))
                    : lsm.stats().spaceAmplification();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("engine", engine);
            row.put("writeAmplification", round(written / (double) userBytes, 2));
            row.put("readAmplificationPagesPerGet", round(gets.logical() / 10_000.0, 2));
            row.put("diskReadsPerGet", round(gets.misses() / 10_000.0, 2));
            row.put("pagesPerScanOf50", round(scans.logical() / 200.0, 2));
            row.put("spaceAmplification", round(space, 2));
            out.add(row);
        }
        return out;
    }

    static double round(double v, int places) {
        return java.math.BigDecimal.valueOf(v).setScale(places, java.math.RoundingMode.HALF_UP).doubleValue();
    }
}
