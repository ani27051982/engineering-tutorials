package com.tutorials.indexing.planner;

import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.table.IndexDef;
import com.tutorials.indexing.table.Row;
import com.tutorials.indexing.table.Schema;
import com.tutorials.indexing.table.Table;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs a {@link Plan} on the real table and indexes and measures it: rows, index entries read,
 * heap rows fetched, and pages read (logical, and how many of those came from the disk). These
 * are the "actual" numbers next to the planner's estimates in EXPLAIN.
 *
 * @author Animesh Kumar Dubey
 */
public final class Executor {

    /**
     * Measured cost of one execution.
     *
     * @param rows          rows that matched
     * @param indexEntries  index entries read
     * @param heapFetches   heap rows fetched through the index
     * @param pagesRead     page accesses (buffer pool hits and misses)
     * @param pagesFromDisk page accesses that read the disk
     * @param randomReads   pages a cold cache would read at random (seeks)
     * @param sequentialReads pages a cold cache would read in order (read-ahead covers gaps of
     *                      up to {@value #READ_AHEAD} pages)
     */
    public record Actual(long rows, long indexEntries, long heapFetches, long pagesRead, long pagesFromDisk,
                         long randomReads, long sequentialReads) {

        /** @return as JSON-ready data */
        public Map<String, Object> describe() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rows", rows);
            m.put("indexEntries", indexEntries);
            m.put("heapFetches", heapFetches);
            m.put("pagesRead", pagesRead);
            m.put("pagesFromDisk", pagesFromDisk);
            m.put("coldRandomReads", randomReads);
            m.put("coldSequentialReads", sequentialReads);
            return m;
        }
    }

    /**
     * Rows returned and what it cost.
     *
     * @param rows   the first {@code maxRows} matching rows, projected to the query's columns
     * @param actual measured cost (counts every matching row)
     */
    public record Result(List<Map<String, Object>> rows, Actual actual) {
    }

    /** Heap pages a cold read skips over and still reads in order (operating-system read-ahead). */
    public static final int READ_AHEAD = 8;

    private Executor() {
    }

    /**
     * What a plan really cost, in the planner's own units: the cold-cache page reads it did
     * (random and sequential) and the tuples and index entries it processed. Comparing it with
     * the estimate separates estimation errors (rows, pages) from the unit prices.
     *
     * @param plan  the plan that ran
     * @param query the query
     * @param a     what it did
     * @param table the table
     * @param cost  unit prices
     * @return the measured cost
     */
    public static double actualCost(Plan plan, Query query, Actual a, Table table, CostModel cost) {
        double io = a.randomReads() * cost.randomPage() + a.sequentialReads() * cost.seqPage();
        if (plan.kind() == Plan.Kind.SEQ_SCAN) {
            return io + table.rowCount() * (cost.cpuTuple() + query.predicateColumns().size() * cost.cpuOperator());
        }
        return io + a.indexEntries() * (cost.cpuIndexTuple() + plan.indexFilter().size() * cost.cpuOperator())
                + a.heapFetches() * (cost.cpuTuple() + plan.heapFilter().size() * cost.cpuOperator());
    }

    /**
     * Runs a plan.
     *
     * @param plan    the plan
     * @param query   the query
     * @param table   the table
     * @param maxRows rows to keep in the result (all are counted)
     * @return rows and measurements
     */
    public static Result run(Plan plan, Query query, Table table, int maxRows) {
        BufferPool pool = table.pool();
        BufferPool.Snapshot before = pool.snapshot();
        List<Map<String, Object>> out = new ArrayList<>();
        long[] count = new long[5]; // rows, entries, heap fetches, cold random reads, cold sequential reads
        if (plan.kind() == Plan.Kind.SEQ_SCAN) {
            count[4] = table.heapPageCount();
            table.scanHeap(r -> {
                if (query.matches(r)) {
                    count[0]++;
                    if (out.size() < maxRows) {
                        out.add(project(r, query));
                    }
                }
                return true;
            });
        } else {
            Table.Index idx = table.index(plan.index());
            IndexDef def = idx.def();
            List<Long> prefix = new ArrayList<>();
            for (String c : plan.seekColumns()) {
                prefix.add(query.eq().get(c));
            }
            List<Long> lo = new ArrayList<>(prefix);
            List<Long> hi = new ArrayList<>(prefix);
            if (plan.rangeColumn() != null) {
                lo.add(query.rangeFrom());
                hi.add(query.rangeTo());
            }
            Key from = Key.of(lo.stream().mapToLong(Long::longValue).toArray());
            Key to = Key.upperBound(def.keyLength(), hi.stream().mapToLong(Long::longValue).toArray());
            boolean only = plan.kind() == Plan.Kind.INDEX_ONLY_SCAN;
            int[] lastHeap = {-1};
            idx.tree().scan(from, to, Integer.MAX_VALUE, (k, v) -> {
                count[1]++;
                Table.Entry e = (Table.Entry) v;
                for (String c : plan.indexFilter()) {
                    if (!query.test(c, indexValue(def, k, e, c))) {
                        return true;
                    }
                }
                if (only) {
                    count[0]++;
                    if (out.size() < maxRows) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        for (String c : query.output()) {
                            m.put(c, show(c, indexValue(def, k, e, c)));
                        }
                        out.add(m);
                    }
                    return true;
                }
                Row r = table.fetch(e.page(), def.primary() ? k.part(0) : def.rowId(k));
                count[2]++;
                int ord = table.heapOrdinal(e.page());
                if (ord != lastHeap[0]) {
                    if (lastHeap[0] >= 0 && ord > lastHeap[0] && ord - lastHeap[0] <= READ_AHEAD) {
                        count[4] += ord - lastHeap[0];
                    } else {
                        count[3]++;
                    }
                    lastHeap[0] = ord;
                }
                if (r != null && query.matches(r)) {
                    count[0]++;
                    if (out.size() < maxRows) {
                        out.add(project(r, query));
                    }
                }
                return true;
            });
        }
        BufferPool.Snapshot d = pool.snapshot().minus(before);
        if (plan.kind() != Plan.Kind.SEQ_SCAN) {
            // the index itself: one seek, then the leaf chain in order
            long indexPages = d.logical() - count[2];
            count[3] += 1;
            count[4] += Math.max(0, indexPages - 1);
        }
        return new Result(out, new Actual(count[0], count[1], count[2], d.logical(), d.misses(), count[3], count[4]));
    }

    private static long indexValue(IndexDef def, Key k, Table.Entry e, String c) {
        if (c.equals("id")) {
            return def.primary() ? k.part(0) : def.rowId(k);
        }
        int i = def.columns().indexOf(c);
        if (i >= 0) {
            return k.part(i);
        }
        return e.include()[def.include().indexOf(c)];
    }

    private static Object show(String c, long v) {
        return c.equals("status") ? Schema.STATUS.get((int) v) : v;
    }

    private static Map<String, Object> project(Row r, Query q) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String c : q.output()) {
            m.put(c, show(c, r.value(c)));
        }
        return m;
    }
}
