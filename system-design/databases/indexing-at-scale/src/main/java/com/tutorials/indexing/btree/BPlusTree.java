package com.tutorials.indexing.btree;

import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A B+ tree whose nodes are pages in a {@link PageStore}, read and written through a
 * {@link BufferPool}, so every lookup, insert, split, merge and range scan is measured in page
 * accesses.
 *
 * <ul>
 *   <li><b>Leaves</b> hold sorted (key, value) entries and are linked both ways, so a range scan
 *       descends once and then walks along the leaf level.</li>
 *   <li><b>Inner pages</b> hold separator keys and child page ids; child {@code i} holds the keys
 *       in {@code [keys[i-1], keys[i])}.</li>
 *   <li><b>Splits.</b> A full leaf normally splits in half. When the new key is the last one of
 *       the page (an append, as with increasing ids or timestamps), the left page keeps
 *       {@code fillFactor} of its capacity and the new key starts the right page. This is the
 *       "rightmost split" of PostgreSQL. When inserts climb through the middle of a page (the
 *       previous insert into the page was just before this one, as with several append points),
 *       the page splits at the insert point instead: InnoDB's insert-direction heuristic. Without
 *       them, sequential inserts would leave every page half empty forever.</li>
 *   <li><b>Merges.</b> With {@code mergeThreshold > 0} an underfull leaf (or inner page) first
 *       borrows an entry from a sibling and otherwise merges with it, the textbook way. With 0
 *       (the PostgreSQL way) only empty pages are removed, so after mass deletes the tree keeps
 *       many nearly empty pages: index bloat, fixed by {@link #bulkLoad rebuilding}.</li>
 *   <li><b>Bulk load</b> builds the tree bottom-up from sorted entries with every page filled to
 *       {@code fillFactor}: how {@code CREATE INDEX} and {@code REINDEX} build an index.</li>
 * </ul>
 * Not thread-safe; the table that owns the tree serialises access.
 *
 * @author Animesh Kumar Dubey
 */
public final class BPlusTree {

    /** Bytes of page header (page LSN, flags, sibling links, free-space pointers). */
    public static final int PAGE_HEADER_BYTES = 64;
    /** Bytes per entry beyond the key and value (item pointer and tuple header). */
    public static final int ENTRY_OVERHEAD_BYTES = 8;
    /** Bytes of a child page pointer in an inner page. */
    public static final int CHILD_POINTER_BYTES = 8;

    /**
     * Shape of one tree.
     *
     * @param file           the file name its pages are counted under
     * @param keyBytes       bytes of one key
     * @param valueBytes     bytes of one value (0 for an index whose key is everything)
     * @param fillFactor     how full bulk-loaded pages and the left half of an append split are
     * @param appendSplit    split at the insert point when the new key is the last of its page
     * @param mergeThreshold an entry count below this share of capacity triggers borrow or merge;
     *                       0 removes only empty pages
     */
    public record Config(String file, int keyBytes, int valueBytes, double fillFactor, boolean appendSplit,
                         double mergeThreshold) {

        /** Validates the parameters. */
        public Config {
            if (fillFactor < 0.1 || fillFactor > 1.0) {
                throw new IllegalArgumentException("fill factor must be between 0.1 and 1");
            }
            if (mergeThreshold < 0 || mergeThreshold > 0.5) {
                throw new IllegalArgumentException("merge threshold must be between 0 and 0.5");
            }
        }

        /**
         * PostgreSQL-like defaults: fill factor 90%, append splits, only empty pages removed.
         *
         * @param file       file name
         * @param keyBytes   key size
         * @param valueBytes value size
         * @return the config
         */
        public static Config of(String file, int keyBytes, int valueBytes) {
            return new Config(file, keyBytes, valueBytes, 0.9, true, 0.0);
        }

        /**
         * A copy with another fill factor.
         *
         * @param ff the fill factor
         * @return the copy
         */
        public Config withFillFactor(double ff) {
            return new Config(file, keyBytes, valueBytes, ff, appendSplit, mergeThreshold);
        }

        /**
         * A copy with or without the append split.
         *
         * @param on whether appends split at the insert point
         * @return the copy
         */
        public Config withAppendSplit(boolean on) {
            return new Config(file, keyBytes, valueBytes, fillFactor, on, mergeThreshold);
        }

        /**
         * A copy with another merge threshold.
         *
         * @param threshold 0 or up to 0.5
         * @return the copy
         */
        public Config withMergeThreshold(double threshold) {
            return new Config(file, keyBytes, valueBytes, fillFactor, appendSplit, threshold);
        }
    }

    /** Called for each entry of a scan; return false to stop. */
    @FunctionalInterface
    public interface Visitor {
        /**
         * One entry.
         *
         * @param key   its key
         * @param value its value
         * @return true to continue
         */
        boolean visit(Key key, Object value);
    }

    /**
     * Shape and history of a tree, computed without touching the buffer pool.
     *
     * @param height      levels including the leaves (1 = the root is a leaf)
     * @param leafPages   leaf pages
     * @param innerPages  inner pages
     * @param entries     entries
     * @param leafFill    entries / (leaf pages x leaf capacity)
     * @param leafCapacity entries that fit in a leaf
     * @param fanout      children that fit in an inner page
     * @param splits      leaf and inner splits so far
     * @param appendSplits splits that used the append rule
     * @param merges      pages merged away so far
     * @param borrows     entries moved between siblings so far
     * @param bytes       leaf and inner pages x page size
     */
    public record Stats(int height, long leafPages, long innerPages, long entries, double leafFill,
                        int leafCapacity, int fanout, long splits, long appendSplits, long merges, long borrows,
                        long bytes) {
    }

    static final class Leaf {
        final ArrayList<Key> keys = new ArrayList<>();
        final ArrayList<Object> vals = new ArrayList<>();
        long next;
        long prev;
        /** Position of the last insert into this page (InnoDB keeps it in the page header). */
        int lastInsert = -1;
    }

    static final class Inner {
        final ArrayList<Key> keys = new ArrayList<>();
        final ArrayList<Long> children = new ArrayList<>();

        int childIndex(Key key) {
            int i = Collections.binarySearch(keys, key);
            return i >= 0 ? i + 1 : -i - 1;
        }
    }

    private final Config config;
    private final BufferPool pool;
    private final PageStore store;
    private final int leafCap;
    private final int innerCap;
    private final int minLeaf;
    private final int minInner;
    private long root;
    private int height = 1;
    private long entries;
    private long splits;
    private long appendSplits;
    private long merges;
    private long borrows;
    private long lastLeaf;

    /**
     * Creates an empty tree (one empty leaf).
     *
     * @param config its shape
     * @param pool   the buffer pool (and through it the disk)
     */
    public BPlusTree(Config config, BufferPool pool) {
        this.config = config;
        this.pool = pool;
        this.store = pool.store();
        int usable = store.pageSize() - PAGE_HEADER_BYTES;
        this.leafCap = usable / (config.keyBytes() + config.valueBytes() + ENTRY_OVERHEAD_BYTES);
        this.innerCap = usable / (config.keyBytes() + CHILD_POINTER_BYTES + ENTRY_OVERHEAD_BYTES);
        if (leafCap < 4 || innerCap < 4) {
            throw new IllegalArgumentException("entries too large for the page size");
        }
        this.minLeaf = config.mergeThreshold() > 0 ? Math.max(1, (int) Math.ceil(leafCap * config.mergeThreshold()))
                : 1;
        this.minInner = config.mergeThreshold() > 0
                ? Math.max(2, (int) Math.ceil(innerCap * config.mergeThreshold())) : 2;
        this.root = allocate(new Leaf());
    }

    /** @return the shape */
    public Config config() {
        return config;
    }

    /** @return entries that fit in one leaf */
    public int leafCapacity() {
        return leafCap;
    }

    /** @return children that fit in one inner page */
    public int fanout() {
        return innerCap;
    }

    /** @return levels including the leaf level */
    public int height() {
        return height;
    }

    /** @return entries */
    public long size() {
        return entries;
    }

    /** @return the leaf page the last {@link #put} wrote to */
    public long lastLeaf() {
        return lastLeaf;
    }

    private long allocate(Object page) {
        long id = store.allocate(config.file(), page);
        pool.created(id);
        return id;
    }

    private void free(long id) {
        pool.dropped(id);
        store.free(id);
    }

    private static int lowerBound(List<Key> keys, Key key) {
        int i = Collections.binarySearch(keys, key);
        return i >= 0 ? i : -i - 1;
    }

    /**
     * Point lookup: one page per level.
     *
     * @param key the key
     * @return its value, or null
     */
    public Object get(Key key) {
        long id = root;
        for (int level = 0; level < height - 1; level++) {
            Inner n = pool.read(id);
            id = n.children.get(n.childIndex(key));
        }
        Leaf leaf = pool.read(id);
        int i = Collections.binarySearch(leaf.keys, key);
        return i >= 0 ? leaf.vals.get(i) : null;
    }

    /**
     * Inserts or replaces an entry.
     *
     * @param key   the key
     * @param value the value
     * @return true if the key was new, false if its value was replaced
     */
    public boolean put(Key key, Object value) {
        long[] ids = new long[height];
        int[] pos = new int[height];
        long id = descend(key, ids, pos);
        Leaf leaf = pool.write(id);
        int i = Collections.binarySearch(leaf.keys, key);
        lastLeaf = id;
        if (i >= 0) {
            leaf.vals.set(i, value);
            return false;
        }
        int at = -i - 1;
        leaf.keys.add(at, key);
        leaf.vals.add(at, value);
        entries++;
        boolean ascending = leaf.lastInsert >= 0 && at == leaf.lastInsert + 1;
        leaf.lastInsert = at;
        if (leaf.keys.size() > leafCap) {
            splitLeaf(ids, pos, id, leaf, at, ascending);
        }
        return true;
    }

    private long descend(Key key, long[] ids, int[] pos) {
        long id = root;
        for (int level = 0; level < height - 1; level++) {
            ids[level] = id;
            Inner n = pool.read(id);
            int c = n.childIndex(key);
            pos[level] = c;
            id = n.children.get(c);
        }
        ids[height - 1] = id;
        return id;
    }

    private void splitLeaf(long[] ids, int[] pos, long leafId, Leaf leaf, int at, boolean ascending) {
        int n = leaf.keys.size();
        int left;
        if (config.appendSplit() && at == n - 1) {
            // an append at the end of the page: keep the page at the fill factor
            left = Math.max(1, Math.min(n - 1, (int) Math.round(leafCap * config.fillFactor())));
            appendSplits++;
        } else if (config.appendSplit() && ascending && at >= n / 2) {
            // ascending inserts in the middle of the page (one of several append points):
            // split at the insert point, so the left page stays as full as it is
            left = at;
            appendSplits++;
        } else {
            left = n / 2;
        }
        Leaf right = new Leaf();
        right.keys.addAll(leaf.keys.subList(left, n));
        right.vals.addAll(leaf.vals.subList(left, n));
        leaf.keys.subList(left, n).clear();
        leaf.vals.subList(left, n).clear();
        long rightId = allocate(right);
        right.prev = leafId;
        right.next = leaf.next;
        if (leaf.next != 0) {
            Leaf after = pool.write(leaf.next);
            after.prev = rightId;
        }
        leaf.next = rightId;
        splits++;
        leaf.lastInsert = at < left ? at : -1;
        right.lastInsert = at >= left ? at - left : -1;
        if (at >= left) {
            lastLeaf = rightId;
        }
        insertIntoParent(ids, pos, ids.length - 1, right.keys.get(0), rightId);
    }

    private void insertIntoParent(long[] ids, int[] pos, int level, Key separator, long newChild) {
        if (level == 0) {
            Inner r = new Inner();
            r.keys.add(separator);
            r.children.add(ids[0]);
            r.children.add(newChild);
            root = allocate(r);
            height++;
            return;
        }
        int pl = level - 1;
        Inner parent = pool.write(ids[pl]);
        int c = pos[pl];
        parent.keys.add(c, separator);
        parent.children.add(c + 1, newChild);
        if (parent.children.size() > innerCap) {
            splitInner(ids, pos, pl, parent, c + 1);
        }
    }

    private void splitInner(long[] ids, int[] pos, int level, Inner node, int insertedAt) {
        int n = node.children.size();
        int left;
        if (config.appendSplit() && insertedAt == n - 1) {
            left = Math.max(2, Math.min(n - 2, (int) Math.round(innerCap * config.fillFactor())));
            appendSplits++;
        } else {
            left = n / 2;
        }
        Inner right = new Inner();
        right.children.addAll(node.children.subList(left, n));
        right.keys.addAll(node.keys.subList(left, n - 1));
        Key up = node.keys.get(left - 1);
        node.children.subList(left, n).clear();
        node.keys.subList(left - 1, n - 1).clear();
        long rightId = allocate(right);
        splits++;
        insertIntoParent(ids, pos, level, up, rightId);
    }

    /**
     * Deletes an entry, then borrows or merges if its page became underfull.
     *
     * @param key the key
     * @return true if it existed
     */
    public boolean remove(Key key) {
        long[] ids = new long[height];
        int[] pos = new int[height];
        long id = descend(key, ids, pos);
        Leaf leaf = pool.write(id);
        int i = Collections.binarySearch(leaf.keys, key);
        if (i < 0) {
            return false;
        }
        leaf.keys.remove(i);
        leaf.vals.remove(i);
        entries--;
        boolean underfull = leaf.keys.isEmpty() || (config.mergeThreshold() > 0 && leaf.keys.size() < minLeaf);
        if (height > 1 && underfull) {
            fixLeaf(ids, pos, id, leaf);
        }
        return true;
    }

    private void fixLeaf(long[] ids, int[] pos, long leafId, Leaf leaf) {
        int pl = height - 2;
        Inner parent = pool.write(ids[pl]);
        int c = pos[pl];
        boolean hasLeft = c > 0;
        boolean hasRight = c < parent.children.size() - 1;
        if (config.mergeThreshold() > 0) {
            if (hasLeft) {
                Leaf left = pool.write(parent.children.get(c - 1));
                if (left.keys.size() > minLeaf) {
                    leaf.keys.add(0, left.keys.removeLast());
                    leaf.vals.add(0, left.vals.removeLast());
                    parent.keys.set(c - 1, leaf.keys.get(0));
                    borrows++;
                    return;
                }
            }
            if (hasRight) {
                Leaf right = pool.write(parent.children.get(c + 1));
                if (right.keys.size() > minLeaf) {
                    leaf.keys.add(right.keys.removeFirst());
                    leaf.vals.add(right.vals.removeFirst());
                    parent.keys.set(c, right.keys.get(0));
                    borrows++;
                    return;
                }
            }
        }
        if (hasLeft) {
            long leftId = parent.children.get(c - 1);
            Leaf left = pool.write(leftId);
            if (left.keys.size() + leaf.keys.size() <= leafCap) {
                left.keys.addAll(leaf.keys);
                left.vals.addAll(leaf.vals);
                left.next = leaf.next;
                if (leaf.next != 0) {
                    Leaf after = pool.write(leaf.next);
                    after.prev = leftId;
                }
                parent.children.remove(c);
                parent.keys.remove(c - 1);
                free(leafId);
                merges++;
                fixInner(ids, pos, pl, parent);
                return;
            }
        }
        if (hasRight) {
            long rightId = parent.children.get(c + 1);
            Leaf right = pool.write(rightId);
            if (right.keys.size() + leaf.keys.size() <= leafCap) {
                leaf.keys.addAll(right.keys);
                leaf.vals.addAll(right.vals);
                leaf.next = right.next;
                if (right.next != 0) {
                    Leaf after = pool.write(right.next);
                    after.prev = leafId;
                }
                parent.children.remove(c + 1);
                parent.keys.remove(c);
                free(rightId);
                merges++;
                fixInner(ids, pos, pl, parent);
            }
        }
    }

    private void fixInner(long[] ids, int[] pos, int level, Inner node) {
        if (level == 0) {
            if (node.children.size() == 1) {
                long old = root;
                root = node.children.get(0);
                height--;
                free(old);
            }
            return;
        }
        if (node.children.size() >= minInner) {
            return;
        }
        long nodeId = ids[level];
        int pl = level - 1;
        Inner parent = pool.write(ids[pl]);
        int c = pos[pl];
        boolean hasLeft = c > 0;
        boolean hasRight = c < parent.children.size() - 1;
        if (hasLeft) {
            Inner left = pool.write(parent.children.get(c - 1));
            if (left.children.size() > minInner) {
                node.children.add(0, left.children.removeLast());
                node.keys.add(0, parent.keys.get(c - 1));
                parent.keys.set(c - 1, left.keys.removeLast());
                borrows++;
                return;
            }
        }
        if (hasRight) {
            Inner right = pool.write(parent.children.get(c + 1));
            if (right.children.size() > minInner) {
                node.children.add(right.children.removeFirst());
                node.keys.add(parent.keys.get(c));
                parent.keys.set(c, right.keys.removeFirst());
                borrows++;
                return;
            }
        }
        if (hasLeft) {
            Inner left = pool.write(parent.children.get(c - 1));
            if (left.children.size() + node.children.size() <= innerCap) {
                left.keys.add(parent.keys.get(c - 1));
                left.keys.addAll(node.keys);
                left.children.addAll(node.children);
                parent.keys.remove(c - 1);
                parent.children.remove(c);
                free(nodeId);
                merges++;
                fixInner(ids, pos, pl, parent);
                return;
            }
        }
        if (hasRight) {
            long rightId = parent.children.get(c + 1);
            Inner right = pool.write(rightId);
            if (right.children.size() + node.children.size() <= innerCap) {
                node.keys.add(parent.keys.get(c));
                node.keys.addAll(right.keys);
                node.children.addAll(right.children);
                parent.keys.remove(c);
                parent.children.remove(c + 1);
                free(rightId);
                merges++;
                fixInner(ids, pos, pl, parent);
            }
        }
    }

    /**
     * Range scan: descends once to {@code from}, then follows the leaf links.
     *
     * @param from    first key (inclusive); a prefix works as a lower bound
     * @param to      last key (inclusive), or null for no upper bound
     * @param limit   stop after this many entries
     * @param visitor called for each entry in key order
     * @return entries visited
     */
    public int scan(Key from, Key to, int limit, Visitor visitor) {
        long id = root;
        for (int level = 0; level < height - 1; level++) {
            Inner n = pool.read(id);
            id = n.children.get(n.childIndex(from));
        }
        Leaf leaf = pool.read(id);
        int i = lowerBound(leaf.keys, from);
        int seen = 0;
        while (true) {
            for (; i < leaf.keys.size(); i++) {
                Key k = leaf.keys.get(i);
                if (to != null && k.compareTo(to) > 0) {
                    return seen;
                }
                seen++;
                if (!visitor.visit(k, leaf.vals.get(i)) || seen >= limit) {
                    return seen;
                }
            }
            if (leaf.next == 0) {
                return seen;
            }
            leaf = pool.read(leaf.next);
            i = 0;
        }
    }

    /**
     * Builds the tree bottom-up from sorted, unique entries, every page filled to the fill
     * factor. The tree must be empty.
     *
     * @param keys   sorted keys
     * @param values their values
     */
    public void bulkLoad(List<Key> keys, List<?> values) {
        if (entries != 0) {
            throw new IllegalStateException("bulk load needs an empty tree");
        }
        if (keys.size() != values.size()) {
            throw new IllegalArgumentException("keys and values differ in length");
        }
        for (int i = 1; i < keys.size(); i++) {
            if (keys.get(i - 1).compareTo(keys.get(i)) >= 0) {
                throw new IllegalArgumentException("keys must be sorted and unique");
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        free(root);
        int perLeaf = Math.max(1, (int) Math.round(leafCap * config.fillFactor()));
        List<Long> level = new ArrayList<>();
        List<Key> firstKeys = new ArrayList<>();
        Leaf prev = null;
        long prevId = 0;
        for (int start = 0; start < keys.size(); start += perLeaf) {
            int end = Math.min(keys.size(), start + perLeaf);
            Leaf leaf = new Leaf();
            leaf.keys.addAll(keys.subList(start, end));
            leaf.vals.addAll(values.subList(start, end));
            long id = allocate(leaf);
            if (prev != null) {
                prev.next = id;
                leaf.prev = prevId;
            }
            prev = leaf;
            prevId = id;
            level.add(id);
            firstKeys.add(leaf.keys.get(0));
        }
        entries = keys.size();
        height = 1;
        int perInner = Math.max(3, (int) Math.round(innerCap * config.fillFactor()));
        while (level.size() > 1) {
            int groups = (level.size() + perInner - 1) / perInner;
            List<Long> up = new ArrayList<>();
            List<Key> upFirst = new ArrayList<>();
            int start = 0;
            for (int g = 0; g < groups; g++) {
                int size = level.size() / groups + (g < level.size() % groups ? 1 : 0);
                Inner node = new Inner();
                for (int j = start; j < start + size; j++) {
                    node.children.add(level.get(j));
                    if (j > start) {
                        node.keys.add(firstKeys.get(j));
                    }
                }
                up.add(allocate(node));
                upFirst.add(firstKeys.get(start));
                start += size;
            }
            level = up;
            firstKeys = upFirst;
            height++;
        }
        root = level.get(0);
    }

    /** Frees every page (DROP INDEX), leaving an empty tree. */
    public void clear() {
        List<Long> all = new ArrayList<>();
        collect(root, 1, all);
        for (long id : all) {
            free(id);
        }
        root = allocate(new Leaf());
        height = 1;
        entries = 0;
    }

    /** Frees every page, the root included (DROP INDEX). The tree must not be used afterwards. */
    public void destroy() {
        List<Long> all = new ArrayList<>();
        collect(root, 1, all);
        for (long id : all) {
            free(id);
        }
        root = 0;
        entries = 0;
    }

    private void collect(long id, int level, List<Long> out) {
        out.add(id);
        if (level < height) {
            Inner n = (Inner) store.content(id);
            for (long child : n.children) {
                collect(child, level + 1, out);
            }
        }
    }

    /** @return every key in order, without counting page accesses (for checks and statistics) */
    public List<Key> keysWithoutIo() {
        long id = root;
        for (int level = 0; level < height - 1; level++) {
            id = ((Inner) store.content(id)).children.get(0);
        }
        List<Key> out = new ArrayList<>((int) entries);
        while (id != 0) {
            Leaf l = (Leaf) store.content(id);
            out.addAll(l.keys);
            id = l.next;
        }
        return out;
    }

    /** @return shape and history, without counting page accesses */
    public Stats stats() {
        long[] counts = new long[2];
        count(root, 1, counts);
        long leaves = counts[0];
        double fill = leaves == 0 ? 0 : (double) entries / (leaves * (double) leafCap);
        return new Stats(height, leaves, counts[1], entries, fill, leafCap, innerCap, splits, appendSplits, merges,
                borrows, (leaves + counts[1]) * store.pageSize());
    }

    private void count(long id, int level, long[] counts) {
        if (level == height) {
            counts[0]++;
            return;
        }
        counts[1]++;
        Inner n = (Inner) store.content(id);
        for (long child : n.children) {
            count(child, level + 1, counts);
        }
    }

    /**
     * Checks the invariants (sorted keys, separators bound their subtrees, linked leaves in key
     * order, entry count) without counting page accesses. For tests.
     *
     * @return null when the tree is valid, otherwise the first problem found
     */
    public String check() {
        List<Long> leaves = new ArrayList<>();
        String problem = checkNode(root, 1, null, null, leaves);
        if (problem != null) {
            return problem;
        }
        long total = 0;
        Key last = null;
        for (int i = 0; i < leaves.size(); i++) {
            Leaf l = (Leaf) store.content(leaves.get(i));
            long expectNext = i + 1 < leaves.size() ? leaves.get(i + 1) : 0;
            long expectPrev = i > 0 ? leaves.get(i - 1) : 0;
            if (l.next != expectNext || l.prev != expectPrev) {
                return "leaf links broken at leaf " + i;
            }
            for (Key k : l.keys) {
                if (last != null && last.compareTo(k) >= 0) {
                    return "keys out of order at " + k;
                }
                last = k;
            }
            total += l.keys.size();
            if (l.keys.size() > leafCap) {
                return "leaf over capacity";
            }
        }
        return total == entries ? null : "entry count " + entries + " but leaves hold " + total;
    }

    private String checkNode(long id, int level, Key lo, Key hi, List<Long> leaves) {
        if (level == height) {
            Leaf l = (Leaf) store.content(id);
            for (Key k : l.keys) {
                if ((lo != null && k.compareTo(lo) < 0) || (hi != null && k.compareTo(hi) >= 0)) {
                    return "key " + k + " outside its separators";
                }
            }
            if (l.keys.isEmpty() && height > 1) {
                return "empty leaf left in the tree";
            }
            leaves.add(id);
            return null;
        }
        Inner n = (Inner) store.content(id);
        if (n.keys.size() != n.children.size() - 1 || n.children.size() < 2 || n.children.size() > innerCap) {
            return "inner page with " + n.children.size() + " children and " + n.keys.size() + " keys";
        }
        for (int i = 0; i < n.children.size(); i++) {
            Key clo = i == 0 ? lo : n.keys.get(i - 1);
            Key chi = i == n.keys.size() ? hi : n.keys.get(i);
            String p = checkNode(n.children.get(i), level + 1, clo, chi, leaves);
            if (p != null) {
                return p;
            }
        }
        return null;
    }
}
