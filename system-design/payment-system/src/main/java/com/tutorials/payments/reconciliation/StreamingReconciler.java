package com.tutorials.payments.reconciliation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Reconciliation at scale: millions of settlement lines matched against the ledger by
 * partition, never as one in-memory join.
 *
 * <p>Two phases, the shape of a Spark or MapReduce job and of a database's grace hash join:
 * <ol>
 *   <li><b>partition</b>: read each input once, as a stream, and append every line to the
 *       spill buffer of partition {@code hash(id) mod P} (files on disk in production;
 *       packed {@code long} arrays here). Both sides use the same hash, so a line and its
 *       counterpart always land in the same partition;</li>
 *   <li><b>match</b>: for each partition alone, sort both sides by id and merge them. Only
 *       one partition's lines are in working memory at a time (1/P of the input), and
 *       partitions are independent, so they run on {@code threads} workers.</li>
 * </ol>
 * Buckets as in {@link Reconciler}: matched, pending (posted after the file's cutoff),
 * missing from the provider, mismatched (amount, currency or type), unexpected in the
 * report, plus duplicate (reported twice). The result is the same whatever {@code P} and
 * {@code threads} are: partitions are merged in order.
 *
 * <p>Limits, checked while reading (the sort key packs the id and the row number into one
 * {@code long}): ids from 0 to 2^39 - 1, and at most 2^24 (16,777,216) lines of one side in
 * one partition. Beyond that, use more partitions.
 *
 * @author Animesh Kumar Dubey
 */
public final class StreamingReconciler {

    /** Currencies by index. */
    public static final String[] CURRENCIES = {"USD", "EUR", "GBP"};

    /** How many breaks of each kind the report lists by id. */
    public static final int SAMPLES = 5;

    /** Largest id the packed sort key can order: 39 bits. */
    static final long MAX_ID = (1L << 39) - 1;

    /** Most lines of one side in one partition: the row number has 24 bits. */
    static final int MAX_ROWS = 1 << 24;

    /** A growable spill buffer of packed lines: id, amount, meta. */
    private static final class Spill {
        long[] data = new long[3 * 1024];
        int rows;

        void add(StreamLine l) {
            if (l.id() < 0 || l.id() > MAX_ID) {
                throw new IllegalArgumentException("line id " + l.id() + " is outside 0 to " + MAX_ID);
            }
            if (rows == MAX_ROWS) {
                throw new IllegalArgumentException("more than " + MAX_ROWS + " lines in one partition: use more"
                        + " partitions");
            }
            if (3 * rows + 3 > data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[3 * rows] = l.id();
            data[3 * rows + 1] = l.amountMinor();
            data[3 * rows + 2] = ((long) l.postedAt() << 16) | ((long) l.currency() << 8) | (l.refund() ? 1 : 0);
            rows++;
        }

        /** @return row indexes sorted by id (id in the high bits, index in the low 24) */
        long[] sortedKeys() {
            long[] keys = new long[rows];
            for (int i = 0; i < rows; i++) {
                keys[i] = (data[3 * i] << 24) | i;
            }
            Arrays.sort(keys);
            return keys;
        }
    }

    private StreamingReconciler() {
    }

    /**
     * @param id         a provider id
     * @param partitions partition count
     * @return its partition (a stable mix of the id, the same for both inputs)
     */
    public static int partitionOf(long id, int partitions) {
        long h = id * 0x9E3779B97F4A7C15L;
        return (int) Math.floorMod(h ^ (h >>> 32), (long) partitions);
    }

    /**
     * Runs the reconciliation.
     *
     * @param ledger     our lines, streamed
     * @param report     the provider's lines, streamed
     * @param cutoff     lines we posted at or after this second of the day are pending
     * @param partitions partition count, 1 to 4096
     * @param threads    workers for the match phase
     * @return the day's break report
     * @throws InterruptedException if interrupted while waiting for workers
     */
    public static BreakReport run(Iterator<StreamLine> ledger, Iterator<StreamLine> report, int cutoff,
                                  int partitions, int threads) throws InterruptedException {
        if (partitions < 1 || partitions > 4096) {
            throw new IllegalArgumentException("partitions must be between 1 and 4096");
        }
        Spill[] ours = new Spill[partitions];
        Spill[] theirs = new Spill[partitions];
        for (int p = 0; p < partitions; p++) {
            ours[p] = new Spill();
            theirs[p] = new Spill();
        }
        long ourLines = 0;
        long theirLines = 0;
        while (ledger.hasNext()) {
            StreamLine l = ledger.next();
            ours[partitionOf(l.id(), partitions)].add(l);
            ourLines++;
        }
        while (report.hasNext()) {
            StreamLine l = report.next();
            theirs[partitionOf(l.id(), partitions)].add(l);
            theirLines++;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads));
        try {
            List<Future<BreakReport.Partition>> futures = new ArrayList<>();
            for (int p = 0; p < partitions; p++) {
                int part = p;
                futures.add(pool.submit(() -> {
                    BreakReport.Partition r = match(part, ours[part], theirs[part], cutoff);
                    ours[part] = null; // a partition's spill is released as soon as it is matched
                    theirs[part] = null;
                    return r;
                }));
            }
            List<BreakReport.Partition> results = new ArrayList<>();
            for (Future<BreakReport.Partition> f : futures) {
                try {
                    results.add(f.get());
                } catch (java.util.concurrent.ExecutionException e) {
                    throw new IllegalStateException("partition failed", e.getCause());
                }
            }
            return BreakReport.of(ourLines, theirLines, partitions, cutoff, results);
        } finally {
            pool.shutdownNow();
        }
    }

    private static BreakReport.Partition match(int partition, Spill ours, Spill theirs, int cutoff) {
        BreakReport.Partition out = new BreakReport.Partition(partition, ours.rows + theirs.rows);
        long[] a = ours.sortedKeys();
        long[] b = theirs.sortedKeys();
        int i = 0;
        int j = 0;
        while (i < a.length || j < b.length) {
            long idA = i < a.length ? a[i] >>> 24 : Long.MAX_VALUE;
            long idB = j < b.length ? b[j] >>> 24 : Long.MAX_VALUE;
            if (idA < idB) {
                int r = (int) (a[i] & 0xFFFFFF);
                int posted = (int) (ours.data[3 * r + 2] >>> 16);
                if (posted >= cutoff) {
                    out.pending++;
                } else {
                    out.addBreak(BreakReport.Kind.MISSING_FROM_PROVIDER, line(ours, r), ours.data[3 * r + 1], 0);
                }
                i++;
            } else if (idB < idA) {
                int r = (int) (b[j] & 0xFFFFFF);
                out.addBreak(BreakReport.Kind.UNEXPECTED_IN_REPORT, line(theirs, r), 0, theirs.data[3 * r + 1]);
                j++;
            } else {
                int ra = (int) (a[i] & 0xFFFFFF);
                int rb = (int) (b[j] & 0xFFFFFF);
                long metaA = ours.data[3 * ra + 2] & 0xFFFF;
                long metaB = theirs.data[3 * rb + 2] & 0xFFFF;
                long amtA = ours.data[3 * ra + 1];
                long amtB = theirs.data[3 * rb + 1];
                if (amtA == amtB && metaA == metaB) {
                    out.matched++;
                    out.matchedMinor[(int) (metaA >>> 8)] += amtA;
                } else {
                    out.addBreak(BreakReport.Kind.MISMATCHED, line(ours, ra), amtA, amtB);
                }
                i++;
                j++;
                while (j < b.length && (b[j] >>> 24) == idA) {
                    int rd = (int) (b[j] & 0xFFFFFF);
                    out.addBreak(BreakReport.Kind.DUPLICATE_IN_REPORT, line(theirs, rd), 0, theirs.data[3 * rd + 1]);
                    j++;
                }
            }
        }
        return out;
    }

    private static StreamLine line(Spill s, int r) {
        long meta = s.data[3 * r + 2];
        return new StreamLine(s.data[3 * r], (meta & 1) == 1, (int) ((meta >>> 8) & 0xFF), s.data[3 * r + 1],
                (int) (meta >>> 16));
    }
}
