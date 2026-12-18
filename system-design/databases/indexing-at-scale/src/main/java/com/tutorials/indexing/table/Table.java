package com.tutorials.indexing.table;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The {@code orders} table: a heap of rows in insertion order plus B+ tree indexes, all stored as
 * pages behind one buffer pool, so every statement's cost is measured in page reads and writes.
 *
 * <ul>
 *   <li><b>Heap.</b> Rows are appended to the last heap page (about 32 rows per 4 KiB page), so
 *       the physical order is the id order and {@code createdAt} is correlated with it.</li>
 *   <li><b>Primary key</b> {@code orders_pkey} maps the id to the heap page (the "TID").</li>
 *   <li><b>Secondary indexes</b> map their key (columns plus row id) to the heap page and the
 *       included columns. Every insert and delete changes every index whose predicate the row
 *       matches: that is the write cost of an index.</li>
 *   <li><b>Index builds.</b> {@link #createIndex} is a blocking build (scan, sort, bulk load,
 *       writers wait); {@link #startOnlineBuild} returns an {@link IndexBuild} that backfills in
 *       small batches while writes go on, logging concurrent changes and applying them before the
 *       index becomes readable.</li>
 * </ul>
 * Not thread-safe: the service serialises statements (an online build releases the lock between
 * batches).
 *
 * @author Animesh Kumar Dubey
 */
public final class Table {

    /** Whether the planner may read an index. */
    public enum IndexState {
        /** Being built: maintained or logged, never read. */
        BUILDING,
        /** Complete and readable. */
        READY
    }

    /**
     * A leaf value of an index: the heap page of the row and the included columns.
     *
     * @param page    heap page id (the TID)
     * @param include included column values, in definition order
     */
    public record Entry(long page, long[] include) {
    }

    /** One index of the table. */
    public static final class Index {
        private final IndexDef def;
        private BPlusTree tree;
        private IndexState state;
        private IndexBuild build;
        private IndexBuild lastBuild;

        Index(IndexDef def, BPlusTree tree, IndexState state) {
            this.def = def;
            this.tree = tree;
            this.state = state;
        }

        /** @return the definition */
        public IndexDef def() {
            return def;
        }

        /** @return the B+ tree */
        public BPlusTree tree() {
            return tree;
        }

        /** @return building or ready */
        public IndexState state() {
            return state;
        }

        /** @return the build in progress, or null */
        public IndexBuild build() {
            return build;
        }

        /** @return the online build that made this index (kept after it finished), or null */
        public IndexBuild lastBuild() {
            return lastBuild;
        }

        void ready() {
            state = IndexState.READY;
            lastBuild = build;
            build = null;
        }
    }

    static final class HeapPage {
        final Row[] slots;
        int used;
        int live;

        HeapPage(int capacity) {
            slots = new Row[capacity];
        }
    }

    /**
     * What a blocking build or a rebuild cost.
     *
     * @param entries       entries in the new index
     * @param pagesRead     pages read (heap or old index), logical
     * @param pagesFromDisk pages read from the disk
     * @param pagesWritten  pages of the new index
     * @param leafFill      leaf fill of the new index
     */
    public record BuildReport(long entries, long pagesRead, long pagesFromDisk, long pagesWritten, double leafFill) {
    }

    private final String name;
    private final BufferPool pool;
    private final PageStore store;
    private final int rowsPerPage;
    private final double indexFillFactor;
    private final double mergeThreshold;
    private final List<Long> heapPages = new ArrayList<>();
    private final Map<Long, Integer> heapOrdinal = new HashMap<>();
    private final Map<Long, Long> rowPage = new HashMap<>();
    private final LinkedHashMap<String, Index> indexes = new LinkedHashMap<>();
    private final Index primary;
    private long nextId = 1;
    private long liveRows;
    private long indexEntryWrites;

    /**
     * Creates an empty table with its primary key, PostgreSQL-like indexes (fill factor 90%, only
     * empty pages removed).
     *
     * @param name file-name prefix of the heap
     * @param pool the buffer pool
     */
    public Table(String name, BufferPool pool) {
        this(name, pool, 0.9, 0.0);
    }

    /**
     * Creates an empty table with its primary key.
     *
     * @param name            file-name prefix of the heap
     * @param pool            the buffer pool
     * @param indexFillFactor fill factor of index builds and append splits
     * @param mergeThreshold  B+ tree merge threshold (0: only empty pages are removed)
     */
    public Table(String name, BufferPool pool, double indexFillFactor, double mergeThreshold) {
        this.name = name;
        this.pool = pool;
        this.store = pool.store();
        this.rowsPerPage = (store.pageSize() - BPlusTree.PAGE_HEADER_BYTES) / Schema.ROW_BYTES;
        this.indexFillFactor = indexFillFactor;
        this.mergeThreshold = mergeThreshold;
        IndexDef pk = IndexDef.primaryKey(name + "_pkey");
        this.primary = new Index(pk, newTree(pk), IndexState.READY);
        indexes.put(pk.name(), primary);
    }

    BPlusTree newTree(IndexDef def) {
        return new BPlusTree(BPlusTree.Config.of(def.name(), def.keyBytes(), def.valueBytes())
                .withFillFactor(indexFillFactor).withMergeThreshold(mergeThreshold), pool);
    }

    /** @return the table name (also the heap's file name) */
    public String name() {
        return name;
    }

    /** @return the buffer pool */
    public BufferPool pool() {
        return pool;
    }

    /** @return rows per heap page */
    public int rowsPerPage() {
        return rowsPerPage;
    }

    /** @return live rows */
    public long rowCount() {
        return liveRows;
    }

    /** @return heap pages */
    public int heapPageCount() {
        return heapPages.size();
    }

    /** @return the id the next insert gets */
    public long nextId() {
        return nextId;
    }

    /** @return index entries inserted or removed by statements so far */
    public long indexEntryWrites() {
        return indexEntryWrites;
    }

    /** @return every index, the primary key first */
    public Collection<Index> indexes() {
        return indexes.values();
    }

    /**
     * One index.
     *
     * @param indexName its name
     * @return the index, or null
     */
    public Index index(String indexName) {
        return indexes.get(indexName);
    }

    /** @return the primary key */
    public Index primaryKey() {
        return primary;
    }

    static Entry entry(IndexDef def, Row row, long page) {
        long[] inc = new long[def.include().size()];
        for (int i = 0; i < inc.length; i++) {
            inc[i] = row.value(def.include().get(i));
        }
        return new Entry(page, inc);
    }

    // ------------------------------------------------------------------ statements

    /**
     * Inserts a row: one heap page plus one leaf per index the row belongs to.
     *
     * @param cols the eight column values
     * @return the new row
     */
    public Row insert(long[] cols) {
        if (cols.length != Schema.COLUMNS.size()) {
            throw new IllegalArgumentException("a row has " + Schema.COLUMNS.size() + " columns");
        }
        Row row = new Row(nextId++, cols.clone());
        long page = heapPages.isEmpty() ? 0 : heapPages.get(heapPages.size() - 1);
        HeapPage hp = page == 0 ? null : pool.write(page);
        if (hp == null || hp.used == rowsPerPage) {
            hp = new HeapPage(rowsPerPage);
            page = store.allocate(name, hp);
            pool.created(page);
            heapOrdinal.put(page, heapPages.size());
            heapPages.add(page);
        }
        hp.slots[hp.used++] = row;
        hp.live++;
        liveRows++;
        rowPage.put(row.id(), page);
        for (Index idx : indexes.values()) {
            indexInsert(idx, row, page);
        }
        return row;
    }

    private void indexInsert(Index idx, Row row, long page) {
        if (idx.state == IndexState.BUILDING) {
            idx.build.logInsert(row);
        } else if (idx.def.matches(row)) {
            idx.tree.put(idx.def.key(row), entry(idx.def, row, page));
            indexEntryWrites++;
        }
    }

    private void indexRemove(Index idx, Row row) {
        if (idx.state == IndexState.BUILDING) {
            idx.build.logDelete(row);
        } else if (idx.def.matches(row)) {
            idx.tree.remove(idx.def.key(row));
            indexEntryWrites++;
        }
    }

    /**
     * Reads a row by id through the primary key.
     *
     * @param id the id
     * @return the row, or null
     */
    public Row get(long id) {
        Entry e = (Entry) primary.tree.get(Key.of(id));
        return e == null ? null : fetch(e.page(), id);
    }

    /**
     * Reads a row from a known heap page (the second half of an index scan).
     *
     * @param page the heap page
     * @param id   the row id
     * @return the row, or null if it is gone
     */
    public Row fetch(long page, long id) {
        HeapPage hp = pool.read(page);
        for (int i = 0; i < hp.used; i++) {
            if (hp.slots[i] != null && hp.slots[i].id() == id) {
                return hp.slots[i];
            }
        }
        return null;
    }

    /**
     * Deletes a row and its index entries.
     *
     * @param id the id
     * @return the deleted row, or null if there was none
     */
    public Row delete(long id) {
        Long page = rowPage.get(id);
        if (page == null) {
            return null;
        }
        Row row = removeFromHeap(page, id);
        rowPage.remove(id);
        liveRows--;
        for (Index idx : indexes.values()) {
            indexRemove(idx, row);
        }
        return row;
    }

    private Row removeFromHeap(long page, long id) {
        HeapPage hp = pool.write(page);
        for (int i = 0; i < hp.used; i++) {
            if (hp.slots[i] != null && hp.slots[i].id() == id) {
                Row r = hp.slots[i];
                hp.slots[i] = null;
                hp.live--;
                return r;
            }
        }
        throw new IllegalStateException("row " + id + " not on its page");
    }

    /**
     * Changes one column in place: every index whose key, included columns or predicate involve
     * the column gets a delete and an insert.
     *
     * @param id     the id
     * @param column the column
     * @param value  the new value
     * @return the new row, or null if there is no such row
     */
    public Row update(long id, String column, long value) {
        Long page = rowPage.get(id);
        if (page == null) {
            return null;
        }
        HeapPage hp = pool.write(page);
        Row old = null;
        int slot = -1;
        for (int i = 0; i < hp.used; i++) {
            if (hp.slots[i] != null && hp.slots[i].id() == id) {
                old = hp.slots[i];
                slot = i;
            }
        }
        if (old == null) {
            throw new IllegalStateException("row " + id + " not on its page");
        }
        Row now = old.with(column, value);
        hp.slots[slot] = now;
        for (Index idx : indexes.values()) {
            IndexDef d = idx.def;
            boolean touches = d.columns().contains(column) || d.include().contains(column)
                    || column.equals(d.partialColumn());
            if (touches) {
                indexRemove(idx, old);
                indexInsert(idx, now, page);
            }
        }
        return now;
    }

    /**
     * Full table scan in physical order.
     *
     * @param visitor called for each live row; return false to stop
     */
    public void scanHeap(Predicate<Row> visitor) {
        for (long page : heapPages) {
            HeapPage hp = pool.read(page);
            for (int i = 0; i < hp.used; i++) {
                if (hp.slots[i] != null && !visitor.test(hp.slots[i])) {
                    return;
                }
            }
        }
    }

    /** @return every live row in physical order, without counting page reads (for statistics and checks) */
    public List<Row> rowsWithoutIo() {
        List<Row> out = new ArrayList<>((int) liveRows);
        for (long page : heapPages) {
            HeapPage hp = (HeapPage) store.content(page);
            for (int i = 0; i < hp.used; i++) {
                if (hp.slots[i] != null) {
                    out.add(hp.slots[i]);
                }
            }
        }
        return out;
    }

    /**
     * Position of a heap page in the file (0 for the first page), so a reader can tell a
     * sequential walk from random jumps.
     *
     * @param page a heap page id
     * @return its position, or -1
     */
    public int heapOrdinal(long page) {
        return heapOrdinal.getOrDefault(page, -1);
    }

    long pageOf(long id) {
        Long p = rowPage.get(id);
        return p == null ? 0 : p;
    }

    // ------------------------------------------------------------------ index DDL

    private void checkNew(IndexDef def) {
        if (indexes.containsKey(def.name())) {
            throw new IllegalArgumentException("index " + def.name() + " already exists");
        }
        if (def.primary()) {
            throw new IllegalArgumentException("the table already has its primary key");
        }
    }

    /**
     * Blocking build: reads the whole heap, sorts, bulk-loads at the fill factor. Writers wait
     * for all of it (the caller holds the lock for the whole build).
     *
     * @param def the definition
     * @return what it cost
     */
    public BuildReport createIndex(IndexDef def) {
        checkNew(def);
        BufferPool.Snapshot before = pool.snapshot();
        List<Map.Entry<Key, Entry>> entries = new ArrayList<>();
        for (long page : heapPages) {
            HeapPage hp = pool.read(page);
            for (int i = 0; i < hp.used; i++) {
                Row r = hp.slots[i];
                if (r != null && def.matches(r)) {
                    entries.add(Map.entry(def.key(r), entry(def, r, page)));
                }
            }
        }
        BufferPool.Snapshot read = pool.snapshot().minus(before);
        entries.sort(Map.Entry.comparingByKey());
        BPlusTree tree = newTree(def);
        tree.bulkLoad(entries.stream().map(Map.Entry::getKey).toList(),
                entries.stream().map(Map.Entry::getValue).toList());
        indexes.put(def.name(), new Index(def, tree, IndexState.READY));
        BPlusTree.Stats s = tree.stats();
        return new BuildReport(s.entries(), read.logical(), read.misses(), s.leafPages() + s.innerPages(), s.leafFill());
    }

    /**
     * Starts an online build: the index exists but is not readable; concurrent changes are logged
     * (unless {@code catchUp} is false, the bug variant) and the caller advances the build with
     * {@link IndexBuild#step()} between other statements.
     *
     * @param def       the definition
     * @param batchRows rows per backfill batch
     * @param catchUp   whether concurrent changes are logged and applied
     * @return the build
     */
    public IndexBuild startOnlineBuild(IndexDef def, int batchRows, boolean catchUp) {
        checkNew(def);
        Index idx = new Index(def, newTree(def), IndexState.BUILDING);
        IndexBuild build = new IndexBuild(this, idx, nextId - 1, batchRows, catchUp);
        idx.build = build;
        indexes.put(def.name(), idx);
        return build;
    }

    /**
     * Drops an index and frees its pages.
     *
     * @param indexName the index
     */
    public void dropIndex(String indexName) {
        Index idx = indexes.get(indexName);
        if (idx == null) {
            throw new java.util.NoSuchElementException("no index " + indexName);
        }
        if (idx == primary) {
            throw new IllegalArgumentException("the primary key cannot be dropped");
        }
        indexes.remove(indexName);
        idx.tree.destroy();
    }

    /**
     * Rebuilds an index from its own entries (REINDEX): a fresh tree bulk-loaded at the fill
     * factor, so the pages a bloated index kept after mass deletes are given back.
     *
     * @param indexName the index
     * @return what it cost
     */
    public BuildReport rebuild(String indexName) {
        Index idx = indexes.get(indexName);
        if (idx == null) {
            throw new java.util.NoSuchElementException("no index " + indexName);
        }
        if (idx.state != IndexState.READY) {
            throw new IllegalStateException("index " + indexName + " is still being built");
        }
        BufferPool.Snapshot before = pool.snapshot();
        List<Key> keys = new ArrayList<>();
        List<Object> vals = new ArrayList<>();
        idx.tree.scan(Key.of(Long.MIN_VALUE), null, Integer.MAX_VALUE, (k, v) -> {
            keys.add(k);
            vals.add(v);
            return true;
        });
        BufferPool.Snapshot read = pool.snapshot().minus(before);
        BPlusTree fresh = newTree(idx.def);
        fresh.bulkLoad(keys, vals);
        idx.tree.destroy();
        idx.tree = fresh;
        BPlusTree.Stats s = fresh.stats();
        return new BuildReport(s.entries(), read.logical(), read.misses(), s.leafPages() + s.innerPages(), s.leafFill());
    }

    /**
     * Checks that every ready index holds exactly the rows it should (for tests and the online
     * build's final verification). No page reads are counted.
     *
     * @param indexName the index
     * @return null if consistent, otherwise the first difference
     */
    public String verifyIndex(String indexName) {
        Index idx = indexes.get(indexName);
        String treeProblem = idx.tree.check();
        if (treeProblem != null) {
            return treeProblem;
        }
        java.util.Set<Key> expected = new java.util.HashSet<>();
        for (Row r : rowsWithoutIo()) {
            if (idx.def.matches(r)) {
                expected.add(idx.def.key(r));
            }
        }
        List<Key> actual = idx.tree.keysWithoutIo();
        java.util.Set<Key> actualSet = new java.util.HashSet<>(actual);
        long missingRows = expected.stream().filter(k -> !actualSet.contains(k)).count();
        long extra = actual.stream().filter(k -> !expected.contains(k)).count();
        if (missingRows + extra == 0) {
            return null;
        }
        return indexName + " is missing " + missingRows + " rows and has " + extra + " entries for rows that are gone";
    }
}
