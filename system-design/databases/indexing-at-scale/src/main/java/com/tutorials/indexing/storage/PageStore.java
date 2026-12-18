package com.tutorials.indexing.storage;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * The simulated disk: fixed-size pages, each owned by one "file" (a table heap, one index, one
 * LSM tree), with every physical page read and write counted per file.
 *
 * <p>A page holds a Java object (a B+ tree node, a heap page, an SSTable block) instead of
 * bytes: the lesson is about how many pages an operation touches, not about the byte layout.
 * Sizes are still accounted in bytes ({@link #pageSize}), so fan-out, fill factor and space
 * amplification come out as they would on a real 4 KiB or 8 KiB page.
 *
 * <p>Nothing here caches: the {@link BufferPool} decides which accesses reach the disk.
 *
 * @author Animesh Kumar Dubey
 */
public final class PageStore {

    /** Counters of one file. */
    public static final class FileStats {
        long reads;
        long writes;
        long livePages;
        long allocated;

        /** @return physical page reads */
        public long reads() {
            return reads;
        }

        /** @return physical page writes */
        public long writes() {
            return writes;
        }

        /** @return pages currently allocated */
        public long livePages() {
            return livePages;
        }

        /** @return pages ever allocated */
        public long allocated() {
            return allocated;
        }
    }

    private final int pageSize;
    private final Map<Long, Object> pages = new HashMap<>();
    private final Map<Long, String> owner = new HashMap<>();
    private final Map<String, FileStats> files = new TreeMap<>();
    private long nextId = 1;
    private long reads;
    private long writes;

    /**
     * Creates an empty disk.
     *
     * @param pageSize bytes per page, for example 4096
     */
    public PageStore(int pageSize) {
        if (pageSize < 512) {
            throw new IllegalArgumentException("page size must be at least 512 bytes");
        }
        this.pageSize = pageSize;
    }

    /** @return bytes per page */
    public int pageSize() {
        return pageSize;
    }

    /**
     * Allocates a page for a file.
     *
     * @param file the owner, for example {@code "idx_user_created"}
     * @param page the page content
     * @return the new page id
     */
    public long allocate(String file, Object page) {
        long id = nextId++;
        pages.put(id, page);
        owner.put(id, file);
        FileStats f = files.computeIfAbsent(file, k -> new FileStats());
        f.livePages++;
        f.allocated++;
        return id;
    }

    /**
     * Frees a page (its content is gone).
     *
     * @param id the page
     */
    public void free(long id) {
        if (pages.remove(id) == null) {
            throw new IllegalStateException("page " + id + " is not allocated");
        }
        files.get(owner.remove(id)).livePages--;
    }

    /**
     * The content of a page. Callers go through the buffer pool first so that the access is
     * counted.
     *
     * @param id the page
     * @return its content
     */
    public Object content(long id) {
        Object p = pages.get(id);
        if (p == null) {
            throw new IllegalStateException("page " + id + " is not allocated");
        }
        return p;
    }

    /**
     * Counts one physical read.
     *
     * @param id the page read
     */
    public void countRead(long id) {
        reads++;
        files.get(owner.get(id)).reads++;
    }

    /**
     * Counts one physical write.
     *
     * @param id the page written
     */
    public void countWrite(long id) {
        writes++;
        files.get(owner.get(id)).writes++;
    }

    /** @return physical reads of every file */
    public long reads() {
        return reads;
    }

    /** @return physical writes of every file */
    public long writes() {
        return writes;
    }

    /**
     * Counters of one file (an empty set for a file never written).
     *
     * @param file the owner name
     * @return its counters
     */
    public FileStats file(String file) {
        return files.getOrDefault(file, new FileStats());
    }

    /** @return the owner of every live page, by file name */
    public Map<String, FileStats> files() {
        return files;
    }

    /**
     * Whether a page belongs to a file.
     *
     * @param id   the page
     * @param file the owner name
     * @return true if it does
     */
    public boolean ownedBy(long id, String file) {
        return file.equals(owner.get(id));
    }
}
