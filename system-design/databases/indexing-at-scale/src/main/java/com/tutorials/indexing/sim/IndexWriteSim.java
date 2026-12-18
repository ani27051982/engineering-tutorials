package com.tutorials.indexing.sim;

import com.tutorials.indexing.metrics.LatencyHistogram;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import com.tutorials.indexing.table.IndexDef;
import com.tutorials.indexing.table.RowGenerator;
import com.tutorials.indexing.table.StandardIndexes;
import com.tutorials.indexing.table.Table;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * The write cost of secondary indexes: the same {@code orders} table with 0, 3 and 8 secondary
 * indexes, 16 writers inserting as fast as the (simulated) disk lets them.
 *
 * <p>The table stands for 10 million rows, sampled 1 in 100 (100,000 rows loaded); the buffer pool
 * is the same size in every run, 10% of the 8-index table's pages, as on one machine. Every insert
 * writes one heap page (cached: appends go to the last page), the primary key (cached: increasing
 * ids append) and one leaf per secondary index; a leaf not in the pool is a disk read before the
 * insert can finish, and every dirtied page is written back later (checkpoints every second and
 * evictions), which the disk does in the background.
 *
 * @author Animesh Kumar Dubey
 */
public final class IndexWriteSim {

    /** Rows loaded before the run. */
    public static final int SAMPLED_ROWS = 100_000;
    /** Inserts measured. */
    public static final int INSERTS = 20_000;
    /** Concurrent writers (closed loop: each sends its next insert when the last one finished). */
    public static final int WRITERS = 16;

    /**
     * One configuration.
     *
     * @param indexes            secondary indexes
     * @param insertsPerSec      throughput
     * @param latencyMs          insert latency p50/p95/p99
     * @param pagesPerInsert     page accesses per insert
     * @param diskReadsPerInsert pages read from disk per insert
     * @param pageWritesPerInsert pages written to disk per insert (write-back included)
     * @param indexEntriesPerInsert index entries written per insert (primary key included)
     * @param tablePages         heap and index pages after the run
     * @param stalls             inserts that waited for background writes
     */
    public record Result(int indexes, double insertsPerSec, double[] latencyMs, double pagesPerInsert,
                         double diskReadsPerInsert, double pageWritesPerInsert, double indexEntriesPerInsert,
                         long tablePages, long stalls) {

        /** @return golden-file data */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("secondaryIndexes", indexes);
            m.put("insertsPerSec", insertsPerSec);
            m.put("insertMs", List.of(latencyMs[0], latencyMs[1], latencyMs[2]));
            m.put("pagesPerInsert", pagesPerInsert);
            m.put("diskReadsPerInsert", diskReadsPerInsert);
            m.put("pageWritesPerInsert", pageWritesPerInsert);
            m.put("indexEntriesPerInsert", indexEntriesPerInsert);
            m.put("tablePages", tablePages);
            m.put("writeStalls", stalls);
            return m;
        }
    }

    private IndexWriteSim() {
    }

    /** @return runs with 0, 3 and 8 secondary indexes */
    public static List<Result> runAll() {
        Table eight = load(8);
        int poolPages = (int) (totalPages(eight) / 10);
        List<Result> out = new ArrayList<>();
        for (int n : new int[] {0, 3, 8}) {
            out.add(run(n == 8 ? eight : load(n), n, poolPages));
        }
        return out;
    }

    private static Table load(int indexes) {
        PageStore store = new PageStore(4096);
        Table t = new Table("orders", new BufferPool(store, 1_000_000));
        for (IndexDef d : StandardIndexes.first(indexes)) {
            t.startOnlineBuild(d, 1, true).runToCompletion();
        }
        RowGenerator gen = new RowGenerator(11, 1_000_000);
        for (int i = 0; i < SAMPLED_ROWS; i++) {
            t.insert(gen.next(t.nextId()));
        }
        return t;
    }

    static long totalPages(Table t) {
        long n = 0;
        for (var f : t.pool().store().files().values()) {
            n += f.livePages();
        }
        return n;
    }

    private record Writer(long readyAt, int id) {
    }

    private static Result run(Table t, int indexes, int poolPages) {
        BufferPool pool = t.pool();
        PageStore store = pool.store();
        pool.checkpoint();
        pool.resize(poolPages);
        RowGenerator gen = new RowGenerator(99, 1_000_000);
        DiskModel disk = new DiskModel(4, 200_000);
        LatencyHistogram latency = Stats.histogram(INSERTS);
        PriorityQueue<Writer> writers = new PriorityQueue<>((a, b) -> a.readyAt != b.readyAt
                ? Long.compare(a.readyAt, b.readyAt) : Integer.compare(a.id, b.id));
        for (int w = 0; w < WRITERS; w++) {
            writers.add(new Writer(w * 10L, w));
        }
        long writesBefore = store.writes();
        long lastWrites = store.writes();
        long entriesBefore = t.indexEntryWrites();
        BufferPool.Snapshot start = pool.snapshot();
        long nextCheckpoint = 1_000_000;
        long finish = 0;
        for (int i = 0; i < INSERTS; i++) {
            Writer w = writers.poll();
            long now = w.readyAt();
            while (now >= nextCheckpoint) {
                pool.checkpoint();
                nextCheckpoint += 1_000_000;
            }
            disk.background((store.writes() - lastWrites) * (double) DiskModel.RANDOM_WRITE_MICROS);
            lastWrites = store.writes();
            long stall = disk.stall(now);
            BufferPool.Snapshot before = pool.snapshot();
            t.insert(gen.next(t.nextId()));
            BufferPool.Snapshot d = pool.snapshot().minus(before);
            long cpu = DiskModel.CPU_PER_OP_MICROS + d.logical() * DiskModel.CPU_PER_PAGE_MICROS;
            long done = disk.commit(disk.read(now + stall + cpu, d.misses()));
            latency.record(done - now);
            finish = Math.max(finish, done);
            writers.add(new Writer(done, w.id()));
        }
        pool.checkpoint();
        BufferPool.Snapshot total = pool.snapshot().minus(start);
        double perSec = INSERTS / (finish / 1e6);
        return new Result(indexes, Stats.round(perSec, 0),
                new double[] {Stats.ms(latency, 0.5), Stats.ms(latency, 0.95), Stats.ms(latency, 0.99)},
                Stats.round(total.logical() / (double) INSERTS, 2), Stats.round(total.misses() / (double) INSERTS, 2),
                Stats.round((store.writes() - writesBefore) / (double) INSERTS, 2),
                Stats.round((t.indexEntryWrites() - entriesBefore) / (double) INSERTS, 2), totalPages(t),
                disk.stalls());
    }
}
