package com.tutorials.indexing.storage;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An LRU buffer pool of {@code capacity} pages in front of the {@link PageStore}.
 *
 * <p>Every page access goes through here: a hit costs nothing on the disk; a miss is one
 * physical read (and may evict the least recently used page, which costs one physical write if
 * it was dirty). A {@link #checkpoint()} writes every dirty page, as a database does
 * periodically so that its log can be truncated. Writes to the same page between two
 * checkpoints coalesce into one page write: that is why a B+ tree's write amplification depends
 * on how often it checkpoints and how large the pool is.
 *
 * <p>Logical reads (hits plus misses) are what the planner's cost model estimates; physical
 * reads are what the disk sees.
 *
 * @author Animesh Kumar Dubey
 */
public final class BufferPool {

    private final PageStore store;
    private int capacity;
    /** page id to dirty flag, in access order (eldest first). */
    private final LinkedHashMap<Long, Boolean> frames = new LinkedHashMap<>(16, 0.75f, true);
    private long hits;
    private long misses;
    private long evictions;
    private long dirtyEvictions;
    private long checkpointWrites;

    /**
     * Creates a pool.
     *
     * @param store    the disk
     * @param capacity pages it can hold, at least 8
     */
    public BufferPool(PageStore store, int capacity) {
        if (capacity < 8) {
            throw new IllegalArgumentException("a buffer pool needs at least 8 pages");
        }
        this.store = store;
        this.capacity = capacity;
    }

    /** @return the disk under the pool */
    public PageStore store() {
        return store;
    }

    /**
     * Changes the size (a restart with another {@code shared_buffers}); evicts as needed.
     *
     * @param pages the new capacity, at least 8
     */
    public void resize(int pages) {
        if (pages < 8) {
            throw new IllegalArgumentException("a buffer pool needs at least 8 pages");
        }
        capacity = pages;
        evictIfFull();
    }

    /** @return pages the pool can hold */
    public int capacity() {
        return capacity;
    }

    /**
     * Reads a page (a hit or a physical read).
     *
     * @param id  the page
     * @param <T> its content type
     * @return its content
     */
    @SuppressWarnings("unchecked")
    public <T> T read(long id) {
        access(id, false);
        return (T) store.content(id);
    }

    /**
     * Reads a page in order to change it: it stays dirty until a checkpoint or its eviction.
     *
     * @param id  the page
     * @param <T> its content type
     * @return its content
     */
    @SuppressWarnings("unchecked")
    public <T> T write(long id) {
        access(id, true);
        return (T) store.content(id);
    }

    /**
     * Registers a page that was just allocated in memory: no read is needed, and it is dirty.
     *
     * @param id the new page
     */
    public void created(long id) {
        frames.put(id, Boolean.TRUE);
        evictIfFull();
    }

    /**
     * Forgets a page that was freed (no write, its content is gone).
     *
     * @param id the page
     */
    public void dropped(long id) {
        frames.remove(id);
    }

    private void access(long id, boolean dirty) {
        Boolean was = frames.get(id);
        if (was != null) {
            hits++;
            if (dirty && !was) {
                frames.put(id, Boolean.TRUE);
            }
            return;
        }
        misses++;
        store.countRead(id);
        frames.put(id, dirty);
        evictIfFull();
    }

    private void evictIfFull() {
        Iterator<Map.Entry<Long, Boolean>> it = frames.entrySet().iterator();
        while (frames.size() > capacity && it.hasNext()) {
            Map.Entry<Long, Boolean> eldest = it.next();
            if (eldest.getValue()) {
                store.countWrite(eldest.getKey());
                dirtyEvictions++;
            }
            evictions++;
            it.remove();
        }
    }

    /**
     * Writes every dirty page and marks it clean.
     *
     * @return pages written
     */
    public int checkpoint() {
        int n = 0;
        for (Map.Entry<Long, Boolean> e : frames.entrySet()) {
            if (e.getValue()) {
                store.countWrite(e.getKey());
                e.setValue(Boolean.FALSE);
                n++;
            }
        }
        checkpointWrites += n;
        return n;
    }

    /** Empties the pool without writing anything (a crash, or a cold restart in a test). */
    public void clear() {
        frames.clear();
    }

    /** @return pages currently dirty */
    public int dirtyPages() {
        int n = 0;
        for (boolean d : frames.values()) {
            if (d) {
                n++;
            }
        }
        return n;
    }

    /** @return accesses served from memory */
    public long hits() {
        return hits;
    }

    /** @return accesses that read the disk */
    public long misses() {
        return misses;
    }

    /** @return hits plus misses */
    public long logicalReads() {
        return hits + misses;
    }

    /** @return pages evicted */
    public long evictions() {
        return evictions;
    }

    /** @return evicted pages that had to be written first */
    public long dirtyEvictions() {
        return dirtyEvictions;
    }

    /** @return pages written by checkpoints */
    public long checkpointWrites() {
        return checkpointWrites;
    }

    /** @return pages held now */
    public int size() {
        return frames.size();
    }

    /**
     * Whether a page is in memory (no access is counted).
     *
     * @param id the page
     * @return true if cached
     */
    public boolean contains(long id) {
        return frames.containsKey(id);
    }

    /** A snapshot of the counters, to measure one operation as a difference. */
    public record Snapshot(long logical, long misses, long diskReads, long diskWrites) {

        /**
         * The difference since an earlier snapshot.
         *
         * @param before the earlier snapshot
         * @return counts of this minus before
         */
        public Snapshot minus(Snapshot before) {
            return new Snapshot(logical - before.logical, misses - before.misses, diskReads - before.diskReads,
                    diskWrites - before.diskWrites);
        }
    }

    /** @return the current counters */
    public Snapshot snapshot() {
        return new Snapshot(hits + misses, misses, store.reads(), store.writes());
    }
}
