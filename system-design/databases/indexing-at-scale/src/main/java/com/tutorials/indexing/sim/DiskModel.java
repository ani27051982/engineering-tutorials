package com.tutorials.indexing.sim;

/**
 * Time model of one SSD with {@code channels} parallel I/O channels, for the virtual-clock
 * simulation. The structures count page reads and writes; this class turns the counts into time.
 *
 * <ul>
 *   <li><b>Foreground reads</b> (buffer-pool misses of a query or an insert) run one after the
 *       other for one request (each needs the page before it), so a request uses one channel at a
 *       time: it takes the channel that frees up first and keeps it for all its reads.
 *       {@link #READ_MICROS} each, plus any queueing behind earlier requests. (Booking every read
 *       on another channel would block all of them until the last read ends, although three are
 *       idle.)</li>
 *   <li><b>Background I/O</b> (checkpoints and dirty-page write-back of a B+ tree, flushes and
 *       compactions of an LSM tree) is added to a backlog that channel 0 works through; while the
 *       backlog is not empty, foreground requests lose that channel. That is how compaction shows
 *       up in read latency.</li>
 *   <li><b>Write stall.</b> When the backlog exceeds {@code stallMicros}, an insert waits until it
 *       is back under the threshold (RocksDB's write stall, PostgreSQL's checkpoint I/O spikes).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class DiskModel {

    /** A random 4 KiB page read (SSD, queue depth 1). */
    public static final long READ_MICROS = 100;
    /** A dirty-page write by the checkpointer or the background writer (sorted, batched). */
    public static final long RANDOM_WRITE_MICROS = 25;
    /** One page of a large sequential read or write (SSTable flush, compaction, index build). */
    public static final long SEQ_PAGE_MICROS = 10;
    /** CPU to work on a page already in memory. */
    public static final long CPU_PER_PAGE_MICROS = 2;
    /** CPU per statement (parse, plan, locks). */
    public static final long CPU_PER_OP_MICROS = 10;
    /** Write-ahead-log flush wait, amortised by group commit. */
    public static final long WAL_MICROS = 20;
    /** Time one commit holds the log (append to the log buffer): commits queue for it. */
    public static final long WAL_SERIAL_MICROS = 8;

    private final long[] free;
    private final long stallMicros;
    private long walFree;
    private double backlog;
    private long bgClock;
    private long stalls;
    private long stallMicrosTotal;

    /**
     * Creates an idle disk.
     *
     * @param channels    parallel channels, at least 2
     * @param stallMicros background backlog above which inserts stall
     */
    public DiskModel(int channels, long stallMicros) {
        if (channels < 2) {
            throw new IllegalArgumentException("need at least 2 channels");
        }
        this.free = new long[channels];
        this.stallMicros = stallMicros;
    }

    /**
     * Lets channel 0 work on the background backlog up to {@code now}.
     *
     * @param now the current time
     */
    public void drainTo(long now) {
        if (backlog <= 0) {
            bgClock = Math.max(bgClock, now);
            return;
        }
        long start = Math.max(bgClock, free[0]);
        if (now > start) {
            double work = Math.min(backlog, now - start);
            backlog -= work;
            bgClock = start + (long) Math.ceil(work);
            free[0] = bgClock;
        }
    }

    /**
     * Queues background work.
     *
     * @param micros device time it needs
     */
    public void background(double micros) {
        backlog += micros;
    }

    /**
     * Runs {@code reads} dependent page reads for one request starting at {@code start}.
     *
     * @param start when the request reaches the disk
     * @param reads page reads it needs
     * @return when the last read completes
     */
    public long read(long start, long reads) {
        if (reads <= 0) {
            return start;
        }
        int best = backlog > 0 ? 1 : 0;
        for (int c = best + 1; c < free.length; c++) {
            if (free[c] < free[best]) {
                best = c;
            }
        }
        long end = Math.max(start, free[best]) + reads * READ_MICROS;
        free[best] = end;
        return end;
    }

    /**
     * Commits through the write-ahead log: commits take the log one at a time for
     * {@link #WAL_SERIAL_MICROS}, then wait {@link #WAL_MICROS} for the group flush.
     *
     * @param ready when the statement's own work is done
     * @return when the commit is durable
     */
    public long commit(long ready) {
        walFree = Math.max(walFree, ready) + WAL_SERIAL_MICROS;
        return walFree + WAL_MICROS;
    }

    /**
     * Makes an insert wait while the backlog is above the stall threshold.
     *
     * @param now when the insert arrives
     * @return how long it waits
     */
    public long stall(long now) {
        drainTo(now);
        if (backlog <= stallMicros) {
            return 0;
        }
        long wait = (long) Math.ceil(backlog - stallMicros);
        backlog -= wait;
        bgClock = Math.max(bgClock, now) + wait;
        free[0] = bgClock;
        stalls++;
        stallMicrosTotal += wait;
        return wait;
    }

    /** @return background device time not yet done */
    public double backlogMicros() {
        return backlog;
    }

    /** @return inserts that stalled */
    public long stalls() {
        return stalls;
    }

    /** @return total stall time */
    public long stallMicrosTotal() {
        return stallMicrosTotal;
    }
}
