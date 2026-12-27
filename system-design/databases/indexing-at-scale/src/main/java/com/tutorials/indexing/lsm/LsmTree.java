package com.tutorials.indexing.lsm;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A log-structured merge tree: writes go to an in-memory memtable (and a write-ahead log),
 * full memtables are written once, sequentially, as immutable sorted files (SSTables), and
 * background compaction merges SSTables so that reads do not have to look at too many of them.
 *
 * <p>Two compaction strategies, the two ends of the trade-off:
 * <ul>
 *   <li><b>Levelled</b> (LevelDB, RocksDB's default): level 0 holds a few overlapping SSTables
 *       straight from flushes; every deeper level is one sorted run, {@code sizeRatio} times larger
 *       than the one above. A level that grows past its target pushes one SSTable down, merged with
 *       the SSTables it overlaps there. At most one SSTable per level can hold a key, so reads and
 *       space stay low; every byte is rewritten several times per level (up to about
 *       {@code sizeRatio}), so writes are amplified most.</li>
 *   <li><b>Tiered</b> (size-tiered, Cassandra's STCS, RocksDB's universal): runs accumulate per
 *       tier; when a tier holds {@code tierFanIn} runs they are merged into one run of the next
 *       tier. Every byte is rewritten once per tier, so writes are cheap; a key can be in a run of
 *       every tier (more reads) and old versions linger until their tier merges (more space).</li>
 * </ul>
 * Each SSTable has fence keys (the first key of every page) and, optionally, a
 * {@link BloomFilter} in memory, so a point lookup reads at most one page of an SSTable and
 * skips most SSTables without reading anything.
 *
 * <p>Page reads of SSTable data go through the {@link BufferPool} (the block cache); flushes and
 * compactions read and write whole files sequentially and bypass it. Write amplification is
 * (bytes flushed + bytes written by compactions) / bytes the user wrote; the WAL is counted
 * separately.
 *
 * @author Animesh Kumar Dubey
 */
public final class LsmTree {

    /** Compaction strategy. */
    public enum Compaction {
        /** One sorted run per level, levels growing by a size ratio. */
        LEVELED,
        /** Runs merged per tier once a tier holds enough of them. */
        TIERED
    }

    /**
     * Shape of one LSM tree.
     *
     * @param file            file name pages are counted under
     * @param keyBytes        bytes per key
     * @param valueBytes      bytes per value
     * @param memtableEntries entries in a full memtable
     * @param compaction      strategy
     * @param sizeRatio       levelled: each level is this many times the previous
     * @param l0Trigger       levelled: level-0 SSTables that trigger a compaction into level 1
     * @param tierFanIn       tiered: runs per tier that trigger a merge
     * @param bloomBitsPerKey 0 for no Bloom filters
     * @param sstableEntries  levelled: entries per SSTable written by compactions
     * @param wal             whether writes are logged before they are acknowledged
     */
    public record Config(String file, int keyBytes, int valueBytes, int memtableEntries, Compaction compaction,
                         int sizeRatio, int l0Trigger, int tierFanIn, int bloomBitsPerKey, int sstableEntries,
                         boolean wal) {

        /**
         * Levelled with RocksDB-like ratios: 4 level-0 files, ratio 10, 10 bits per key.
         *
         * @param file            file name
         * @param keyBytes        key size
         * @param valueBytes      value size
         * @param memtableEntries memtable size in entries
         * @return the config
         */
        public static Config leveled(String file, int keyBytes, int valueBytes, int memtableEntries) {
            return new Config(file, keyBytes, valueBytes, memtableEntries, Compaction.LEVELED, 10, 4, 4, 10,
                    memtableEntries, true);
        }

        /**
         * Size-tiered: 4 runs per tier, 10 bits per key.
         *
         * @param file            file name
         * @param keyBytes        key size
         * @param valueBytes      value size
         * @param memtableEntries memtable size in entries
         * @return the config
         */
        public static Config tiered(String file, int keyBytes, int valueBytes, int memtableEntries) {
            return new Config(file, keyBytes, valueBytes, memtableEntries, Compaction.TIERED, 10, 4, 4, 10,
                    memtableEntries, true);
        }

        /**
         * A copy with another Bloom filter size.
         *
         * @param bits bits per key, 0 for none
         * @return the copy
         */
        public Config withBloomBits(int bits) {
            return new Config(file, keyBytes, valueBytes, memtableEntries, compaction, sizeRatio, l0Trigger, tierFanIn,
                    bits, sstableEntries, wal);
        }

        /**
         * A copy with or without the write-ahead log.
         *
         * @param on whether to log
         * @return the copy
         */
        public Config withWal(boolean on) {
            return new Config(file, keyBytes, valueBytes, memtableEntries, compaction, sizeRatio, l0Trigger, tierFanIn,
                    bloomBitsPerKey, sstableEntries, on);
        }

        int entryBytes() {
            return keyBytes + valueBytes;
        }
    }

    /** A value or a tombstone, with the sequence number of the write that made it. */
    record Cell(Object value, long seq, boolean tombstone) {
    }

    /** One write in the write-ahead log. */
    private record LogRecord(Key key, Cell cell) {
    }

    /** One page of an SSTable. */
    record Block(SSTable table, int index) {
    }

    /** An immutable sorted file. */
    final class SSTable {
        final long id;
        final Key[] keys;
        final Cell[] cells;
        final long[] pages;
        final Key[] fence;
        final BloomFilter bloom;
        final long maxSeq;
        int level;

        SSTable(long id, List<Key> keyList, List<Cell> cellList) {
            this.id = id;
            this.keys = keyList.toArray(new Key[0]);
            this.cells = cellList.toArray(new Cell[0]);
            int pageCount = (keys.length + perPage - 1) / perPage;
            this.pages = new long[pageCount];
            this.fence = new Key[pageCount];
            long seq = 0;
            for (Cell c : cells) {
                seq = Math.max(seq, c.seq());
            }
            this.maxSeq = seq;
            for (int p = 0; p < pageCount; p++) {
                pages[p] = store.allocate(config.file(), new Block(this, p));
                store.countWrite(pages[p]);
                fence[p] = keys[p * perPage];
            }
            if (config.bloomBitsPerKey() > 0) {
                bloom = new BloomFilter(keys.length, config.bloomBitsPerKey());
                for (Key k : keys) {
                    bloom.add(k);
                }
            } else {
                bloom = null;
            }
        }

        Key min() {
            return keys[0];
        }

        Key max() {
            return keys[keys.length - 1];
        }

        long bytes() {
            return (long) pages.length * store.pageSize();
        }

        int pageOf(int index) {
            return index / perPage;
        }

        void delete() {
            for (long p : pages) {
                pool.dropped(p);
                store.free(p);
            }
        }
    }

    /**
     * Shape and cost counters.
     *
     * @param levels            per level (levelled) or tier (tiered): SSTables, entries, bytes
     * @param memtableEntries   entries in the memtable
     * @param userBytes         bytes the user wrote (puts and deletes)
     * @param flushedBytes      bytes written by memtable flushes
     * @param compactedBytes    bytes written by compactions
     * @param compactionReadBytes bytes read by compactions
     * @param walBytes          bytes appended to the write-ahead log
     * @param compactions       compactions run
     * @param writeAmplification (flushed + compacted) / user bytes
     * @param diskBytes         bytes of all live SSTables
     * @param liveBytes         bytes of the live (newest, not deleted) entries
     * @param spaceAmplification disk bytes / live bytes
     * @param bloomBytes        memory used by Bloom filters
     * @param lookups           point lookups
     * @param tablesProbed      SSTable pages read by point lookups
     * @param bloomSkips        SSTables skipped thanks to a Bloom filter
     * @param bloomFalsePositives Bloom "maybe" answers that found nothing
     */
    public record Stats(List<List<Long>> levels, long memtableEntries, long userBytes, long flushedBytes,
                        long compactedBytes, long compactionReadBytes, long walBytes, long compactions,
                        double writeAmplification, long diskBytes, long liveBytes, double spaceAmplification,
                        long bloomBytes, long lookups, long tablesProbed, long bloomSkips, long bloomFalsePositives) {
    }

    private final Config config;
    private final BufferPool pool;
    private final PageStore store;
    private final int perPage;
    private final TreeMap<Key, Cell> memtable = new TreeMap<>();
    /** The write-ahead log since the last flush (a list that survives {@link #crash}, standing for a file on disk). */
    private final List<LogRecord> log = new ArrayList<>();
    /** Levelled: index 0 is level 0 (newest first, overlapping), deeper levels sorted by key. Tiered: runs per tier, newest first. */
    private final List<List<SSTable>> levels = new ArrayList<>();
    private final List<Key> compactCursor = new ArrayList<>();
    private List<SSTable> order;
    private long seq;
    private long tableIds;
    private long userBytes;
    private long flushedBytes;
    private long compactedBytes;
    private long compactionReadBytes;
    private long walBytes;
    private long compactions;
    private long lookups;
    private long tablesProbed;
    private long bloomSkips;
    private long bloomFalsePositives;

    /**
     * Creates an empty tree.
     *
     * @param config its shape
     * @param pool   block cache (and through it the disk)
     */
    public LsmTree(Config config, BufferPool pool) {
        this.config = config;
        this.pool = pool;
        this.store = pool.store();
        this.perPage = (store.pageSize() - BPlusTree.PAGE_HEADER_BYTES)
                / (config.entryBytes() + BPlusTree.ENTRY_OVERHEAD_BYTES);
        levels.add(new ArrayList<>());
    }

    /** @return the shape */
    public Config config() {
        return config;
    }

    /** @return entries per SSTable page */
    public int entriesPerPage() {
        return perPage;
    }

    /**
     * Inserts or overwrites.
     *
     * @param key   the key
     * @param value the value
     */
    public void put(Key key, Object value) {
        write(key, new Cell(value, ++seq, false), config.entryBytes());
    }

    /**
     * Deletes by writing a tombstone; the old value disappears when a compaction reaches the
     * bottom level (or tier).
     *
     * @param key the key
     */
    public void delete(Key key) {
        write(key, new Cell(null, ++seq, true), config.keyBytes() + 8);
    }

    private void write(Key key, Cell cell, int bytes) {
        userBytes += bytes;
        if (config.wal()) {
            log.add(new LogRecord(key, cell)); // before the memtable: that is what "write-ahead" means
            walBytes += bytes;
        }
        memtable.put(key, cell);
        // The second bound is for a few keys overwritten again and again: the memtable stays small
        // then, but the log must not grow for ever (RocksDB's max_total_wal_size).
        if (memtable.size() >= config.memtableEntries() || log.size() >= 4L * config.memtableEntries()) {
            flush();
        }
    }

    /** Writes the memtable as a level-0 SSTable (or a tier-0 run), then compacts if needed. */
    public void flush() {
        if (memtable.isEmpty()) {
            return;
        }
        SSTable t = new SSTable(++tableIds, new ArrayList<>(memtable.keySet()), new ArrayList<>(memtable.values()));
        flushedBytes += t.bytes();
        memtable.clear();
        log.clear(); // the SSTable holds these writes now
        levels.get(0).add(0, t);
        order = null;
        if (config.compaction() == Compaction.LEVELED) {
            compactLeveled();
        } else {
            compactTiered();
        }
    }

    // ------------------------------------------------------------------ compaction

    private List<SSTable> merge(List<SSTable> inputs, boolean dropTombstones, int maxEntries) {
        int total = 0;
        for (SSTable t : inputs) {
            total += t.keys.length;
            compactionReadBytes += t.bytes();
            for (long p : t.pages) {
                store.countRead(p);
            }
        }
        Key[] keys = new Key[total];
        Cell[] cells = new Cell[total];
        int n = 0;
        for (SSTable t : inputs) {
            System.arraycopy(t.keys, 0, keys, n, t.keys.length);
            System.arraycopy(t.cells, 0, cells, n, t.cells.length);
            n += t.keys.length;
        }
        Integer[] order = new Integer[total];
        for (int i = 0; i < total; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.<Integer, Key>comparing(i -> keys[i]).thenComparing(i -> -cells[i].seq()));
        List<SSTable> out = new ArrayList<>();
        List<Key> outKeys = new ArrayList<>();
        List<Cell> outCells = new ArrayList<>();
        Key last = null;
        for (int idx : order) {
            if (last != null && last.equals(keys[idx])) {
                continue; // an older version of a key already taken
            }
            last = keys[idx];
            if (dropTombstones && cells[idx].tombstone()) {
                continue;
            }
            outKeys.add(keys[idx]);
            outCells.add(cells[idx]);
            if (outKeys.size() >= maxEntries) {
                out.add(newTable(outKeys, outCells));
                outKeys = new ArrayList<>();
                outCells = new ArrayList<>();
            }
        }
        if (!outKeys.isEmpty()) {
            out.add(newTable(outKeys, outCells));
        }
        for (SSTable t : inputs) {
            t.delete();
        }
        order = null;
        compactions++;
        return out;
    }

    private SSTable newTable(List<Key> keys, List<Cell> cells) {
        SSTable t = new SSTable(++tableIds, keys, cells);
        compactedBytes += t.bytes();
        return t;
    }

    private long targetBytes(int level) {
        long base = (long) config.l0Trigger() * config.memtableEntries() * config.entryBytes();
        for (int i = 1; i < level; i++) {
            base *= config.sizeRatio();
        }
        return base;
    }

    private long levelBytes(int level) {
        long b = 0;
        for (SSTable t : levels.get(level)) {
            b += t.bytes();
        }
        return b;
    }

    private boolean nothingBelow(int level) {
        for (int i = level + 1; i < levels.size(); i++) {
            if (!levels.get(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private void ensureLevel(int level) {
        while (levels.size() <= level) {
            levels.add(new ArrayList<>());
        }
        while (compactCursor.size() <= level) {
            compactCursor.add(null);
        }
    }

    private static List<SSTable> overlapping(List<SSTable> level, Key lo, Key hi) {
        List<SSTable> out = new ArrayList<>();
        for (SSTable t : level) {
            if (t.max().compareTo(lo) >= 0 && t.min().compareTo(hi) <= 0) {
                out.add(t);
            }
        }
        return out;
    }

    private void compactLeveled() {
        List<SSTable> l0 = levels.get(0);
        if (l0.size() >= config.l0Trigger()) {
            ensureLevel(1);
            Key lo = l0.get(0).min();
            Key hi = l0.get(0).max();
            for (SSTable t : l0) {
                lo = t.min().compareTo(lo) < 0 ? t.min() : lo;
                hi = t.max().compareTo(hi) > 0 ? t.max() : hi;
            }
            List<SSTable> inputs = new ArrayList<>(l0);
            List<SSTable> l1Inputs = overlapping(levels.get(1), lo, hi);
            inputs.addAll(l1Inputs);
            List<SSTable> out = merge(inputs, nothingBelow(1), config.sstableEntries());
            l0.clear();
            levels.get(1).removeAll(l1Inputs);
            out.forEach(t -> t.level = 1);
            levels.get(1).addAll(out);
            levels.get(1).sort(Comparator.comparing(SSTable::min));
        }
        for (int level = 1; level < levels.size(); level++) {
            while (levelBytes(level) > targetBytes(level)) {
                ensureLevel(level + 1);
                List<SSTable> here = levels.get(level);
                Key cursor = compactCursor.get(level);
                SSTable pick = here.get(0);
                if (cursor != null) {
                    for (SSTable t : here) {
                        if (t.min().compareTo(cursor) > 0) {
                            pick = t;
                            break;
                        }
                    }
                }
                compactCursor.set(level, pick.max());
                List<SSTable> below = overlapping(levels.get(level + 1), pick.min(), pick.max());
                List<SSTable> inputs = new ArrayList<>(below);
                inputs.add(0, pick);
                List<SSTable> out = merge(inputs, nothingBelow(level + 1), config.sstableEntries());
                here.remove(pick);
                levels.get(level + 1).removeAll(below);
                int target = level + 1;
                out.forEach(t -> t.level = target);
                levels.get(level + 1).addAll(out);
                levels.get(level + 1).sort(Comparator.comparing(SSTable::min));
            }
        }
    }

    private void compactTiered() {
        for (int tier = 0; tier < levels.size(); tier++) {
            List<SSTable> runs = levels.get(tier);
            if (runs.size() >= config.tierFanIn()) {
                ensureLevel(tier + 1);
                List<SSTable> inputs = new ArrayList<>(runs);
                List<SSTable> out = merge(inputs, nothingBelow(tier), Integer.MAX_VALUE);
                runs.clear();
                int target = tier + 1;
                out.forEach(t -> t.level = target);
                levels.get(tier + 1).addAll(0, out);
            }
        }
    }

    // ------------------------------------------------------------------ reads

    private List<SSTable> searchOrder() {
        if (order != null) {
            return order;
        }
        order = new ArrayList<>();
        if (config.compaction() == Compaction.LEVELED) {
            for (List<SSTable> level : levels) {
                order.addAll(level);
            }
        } else {
            for (List<SSTable> tier : levels) {
                order.addAll(tier);
            }
            order.sort(Comparator.comparingLong((SSTable t) -> t.maxSeq).reversed());
        }
        order = List.copyOf(order);
        return order;
    }

    /**
     * Point lookup: the memtable, then SSTables newest first, each skipped by its key range or
     * Bloom filter when it cannot hold the key; one page read for each SSTable actually probed.
     *
     * @param key the key
     * @return its newest value, or null if absent or deleted
     */
    public Object get(Key key) {
        lookups++;
        Cell c = memtable.get(key);
        if (c != null) {
            return c.tombstone() ? null : c.value();
        }
        for (SSTable t : searchOrder()) {
            if (key.compareTo(t.min()) < 0 || key.compareTo(t.max()) > 0) {
                continue;
            }
            if (t.bloom != null && !t.bloom.mightContain(key)) {
                bloomSkips++;
                continue;
            }
            int page = floorPage(t, key);
            pool.read(t.pages[page]);
            tablesProbed++;
            int from = page * perPage;
            int to = Math.min(t.keys.length, from + perPage);
            int i = Arrays.binarySearch(t.keys, from, to, key);
            if (i >= 0) {
                Cell hit = t.cells[i];
                return hit.tombstone() ? null : hit.value();
            }
            if (t.bloom != null) {
                bloomFalsePositives++;
            }
        }
        return null;
    }

    private static int firstIndex(SSTable t, Key key, boolean inclusive) {
        int i = Arrays.binarySearch(t.keys, key);
        if (i >= 0) {
            return inclusive ? i : i + 1;
        }
        return -i - 1;
    }

    private static int floorPage(SSTable t, Key key) {
        int i = Arrays.binarySearch(t.fence, key);
        return i >= 0 ? i : Math.max(0, -i - 2);
    }

    /**
     * Range scan: merges the memtable and every SSTable that overlaps the range, newest version
     * of each key winning, tombstones hiding older values. Reads, in each overlapping SSTable, the
     * pages from the start of the range to the last key returned.
     *
     * @param from    first key (inclusive)
     * @param to      last key (inclusive)
     * @param limit   at most this many entries
     * @param visitor called in key order
     * @return entries visited
     */
    public int scan(Key from, Key to, int limit, BPlusTree.Visitor visitor) {
        if (from.compareTo(to) > 0) {
            return 0; // an empty range, as in the B+ tree
        }
        // Merge in chunks: each chunk takes at most cap entries from any one source, so a chunk
        // is exact up to its bound; if tombstones or older versions used up the chunk before
        // `limit` live entries were found, the next chunk starts just after the bound.
        int cap = (int) Math.min(Integer.MAX_VALUE, limit * 2L + 16);
        Key cursor = from;
        boolean inclusive = true;
        Key bound = to;
        int seen = 0;
        Key lastKey = from;
        boolean stop = false;
        while (!stop) {
            TreeMap<Key, Cell> merged = new TreeMap<>();
            bound = to;
            int taken = 0;
            for (Map.Entry<Key, Cell> e : memtable.subMap(cursor, inclusive, to, true).entrySet()) {
                merged.put(e.getKey(), e.getValue());
                if (++taken >= cap) {
                    bound = e.getKey();
                    break;
                }
            }
            for (SSTable t : searchOrder()) {
                if (t.max().compareTo(cursor) < 0 || t.min().compareTo(bound) > 0) {
                    continue;
                }
                int start = firstIndex(t, cursor, inclusive);
                int n = 0;
                for (int i = start; i < t.keys.length && n < cap && t.keys[i].compareTo(bound) <= 0; i++, n++) {
                    Cell old = merged.get(t.keys[i]);
                    if (old == null || old.seq() < t.cells[i].seq()) {
                        merged.put(t.keys[i], t.cells[i]);
                    }
                    if (n + 1 == cap && t.keys[i].compareTo(bound) < 0) {
                        bound = t.keys[i];
                    }
                }
            }
            for (Map.Entry<Key, Cell> e : merged.headMap(bound, true).entrySet()) {
                if (e.getValue().tombstone()) {
                    continue;
                }
                seen++;
                lastKey = e.getKey();
                if (!visitor.visit(e.getKey(), e.getValue().value()) || seen >= limit) {
                    stop = true;
                    break;
                }
            }
            if (bound.compareTo(to) >= 0) {
                stop = true;
            }
            cursor = bound;
            inclusive = false;
        }
        List<SSTable> tables = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        for (SSTable t : searchOrder()) {
            if (t.max().compareTo(from) < 0 || t.min().compareTo(bound) > 0) {
                continue;
            }
            tables.add(t);
            starts.add(firstIndex(t, from, true));
        }
        // The merging iterator seeks every run: each level-0 SSTable and each tier's run reads the
        // page holding the first key >= from; a deeper level reads it in the one SSTable the seek
        // lands in. Then each run reads on up to the last key returned.
        java.util.Set<Integer> seekedLevels = new java.util.HashSet<>();
        for (int j = 0; j < tables.size(); j++) {
            SSTable t = tables.get(j);
            boolean ownRun = config.compaction() == Compaction.TIERED || t.level == 0;
            if (t.min().compareTo(lastKey) > 0) {
                if (ownRun || seekedLevels.add(t.level)) {
                    pool.read(t.pages[t.pageOf(Math.min(starts.get(j), t.keys.length - 1))]);
                }
                continue;
            }
            seekedLevels.add(t.level);
            int start = Math.min(starts.get(j), t.keys.length - 1);
            int end = Arrays.binarySearch(t.keys, lastKey);
            end = end >= 0 ? end : Math.max(start, -end - 2);
            for (int p = t.pageOf(start); p <= t.pageOf(Math.max(start, end)); p++) {
                pool.read(t.pages[p]);
            }
        }
        return seen;
    }

    // ------------------------------------------------------------------ failures and stats

    /**
     * A crash and a restart: the block cache and the memtable are lost, then the memtable is
     * rebuilt from the write-ahead log, if there is one.
     *
     * @return keys whose last acknowledged write was lost
     */
    public int crash() {
        pool.clear();
        int before = memtable.size();
        memtable.clear();
        for (LogRecord r : log) {
            memtable.put(r.key(), r.cell());
        }
        return before - memtable.size();
    }

    /** @return live entries (newest version present and not a tombstone), without page I/O */
    public long liveEntries() {
        TreeMap<Key, Cell> newest = new TreeMap<>();
        for (SSTable t : searchOrder()) {
            for (int i = 0; i < t.keys.length; i++) {
                Cell old = newest.get(t.keys[i]);
                if (old == null || old.seq() < t.cells[i].seq()) {
                    newest.put(t.keys[i], t.cells[i]);
                }
            }
        }
        newest.putAll(memtable);
        return newest.values().stream().filter(c -> !c.tombstone()).count();
    }

    /** @return SSTables (levelled) or runs (tiered) in total */
    public int tables() {
        int n = 0;
        for (List<SSTable> l : levels) {
            n += l.size();
        }
        return n;
    }

    /** @return shape and counters */
    public Stats stats() {
        List<List<Long>> shape = new ArrayList<>();
        long disk = 0;
        long bloom = 0;
        for (List<SSTable> level : levels) {
            long entries = 0;
            long bytes = 0;
            for (SSTable t : level) {
                entries += t.keys.length;
                bytes += t.bytes();
                bloom += t.bloom == null ? 0 : t.bloom.bytes();
            }
            shape.add(List.of((long) level.size(), entries, bytes));
            disk += bytes;
        }
        long live = liveEntries() * config.entryBytes();
        double wa = userBytes == 0 ? 0 : (double) (flushedBytes + compactedBytes) / userBytes;
        double sa = live == 0 ? 0 : (double) disk / live;
        return new Stats(shape, memtable.size(), userBytes, flushedBytes, compactedBytes, compactionReadBytes, walBytes,
                compactions, wa, disk, live, sa, bloom, lookups, tablesProbed, bloomSkips, bloomFalsePositives);
    }
}
