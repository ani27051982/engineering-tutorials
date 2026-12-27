package com.tutorials.indexing.planner;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.table.IndexDef;
import com.tutorials.indexing.table.Table;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small cost-based planner: for a {@link Query} it costs a sequential scan and every usable
 * index (as an index scan, or an index-only scan when the index holds every needed column) and
 * picks the cheapest, the way PostgreSQL's {@code cost_seqscan} and {@code cost_index} do, in
 * simplified form.
 *
 * <ul>
 *   <li><b>Usable index.</b> Its leading columns must match equality predicates (the seek
 *       prefix), optionally followed by one column with the range predicate: equality first,
 *       range last. An index on {@code (createdAt, userId)} cannot seek on {@code userId}; it can
 *       only scan the whole date range and filter. A partial index is usable only when the query
 *       has the same predicate.</li>
 *   <li><b>Index cost.</b> One random page for the first leaf (inner pages are assumed cached),
 *       a sequential page for each further leaf, CPU per entry. Then, unless it is index-only,
 *       the heap pages: for rows scattered over the heap each fetch is a random page (pages
 *       fetched {@code T(1 - e^(-N/T))}); for a column correlated with the physical order the
 *       matching rows sit on few, consecutive pages. The two are blended by the square of the
 *       correlation, as PostgreSQL does.</li>
 *   <li><b>Scan cost.</b> Every heap page once, sequentially, plus CPU per row.</li>
 * </ul>
 * Selectivities come from {@link Statistics}; without them the default guesses make it choose
 * badly, which a test shows.
 *
 * @author Animesh Kumar Dubey
 */
public final class Planner {

    /**
     * The decision.
     *
     * @param chosen     the cheapest plan
     * @param considered every plan costed, cheapest first
     */
    public record Choice(Plan chosen, List<Plan> considered) {

        /** @return EXPLAIN-like data: the chosen plan, then the others with their costs */
        public Map<String, Object> describe() {
            Map<String, Object> m = new LinkedHashMap<>(chosen.describe());
            List<Map<String, Object>> others = new ArrayList<>();
            for (Plan p : considered) {
                if (p != chosen) {
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("plan", p.name());
                    o.put("cost", Math.round(p.cost() * 100) / 100.0);
                    others.add(o);
                }
            }
            m.put("rejected", others);
            return m;
        }
    }

    private Planner() {
    }

    /**
     * Plans a query.
     *
     * @param query the query
     * @param table the table (for its indexes)
     * @param stats statistics (from ANALYZE, or {@link Statistics#none})
     * @param cost  cost units
     * @return the chosen plan and the alternatives
     */
    public static Choice plan(Query query, Table table, Statistics stats, CostModel cost) {
        List<Plan> plans = new ArrayList<>();
        double rows = Math.max(1, stats.rows());
        double heapPages = Math.max(1, stats.heapPages());
        double sel = 1;
        for (String c : query.eq().keySet()) {
            sel *= stats.eq(c, query.eq().get(c));
        }
        if (query.rangeColumn() != null) {
            sel *= stats.range(query.rangeColumn(), query.rangeFrom(), query.rangeTo());
        }
        double outRows = Math.max(1, rows * sel);
        int preds = query.predicateColumns().size();
        plans.add(new Plan(Plan.Kind.SEQ_SCAN, null, List.of(), null, List.of(), query.predicateColumns(), outRows,
                0, heapPages, heapPages * cost.seqPage() + rows * (cost.cpuTuple() + preds * cost.cpuOperator())));
        for (Table.Index idx : table.indexes()) {
            if (idx.state() != Table.IndexState.READY) {
                continue;
            }
            Plan p = indexPlan(query, idx, stats, cost, rows, heapPages, outRows);
            if (p != null) {
                plans.add(p);
            }
        }
        plans.sort(Comparator.comparingDouble(Plan::cost).thenComparing(p -> p.index() == null ? "" : p.index()));
        return new Choice(plans.get(0), plans);
    }

    private static Plan indexPlan(Query q, Table.Index idx, Statistics stats, CostModel cost, double rows,
                                  double heapPages, double outRows) {
        IndexDef def = idx.def();
        if (def.partial()) {
            Long v = q.eq().get(def.partialColumn());
            if (v == null || v != def.partialValue()) {
                return null; // the index lacks the rows the query may need
            }
        }
        List<String> seek = new ArrayList<>();
        int i = 0;
        while (i < def.columns().size() && q.eq().containsKey(def.columns().get(i))) {
            seek.add(def.columns().get(i));
            i++;
        }
        String range = i < def.columns().size() && def.columns().get(i).equals(q.rangeColumn()) ? q.rangeColumn() : null;
        if (seek.isEmpty() && range == null && !def.partial()) {
            return null; // nothing to seek on (a partial index can still be read whole)
        }
        double seekSel = 1;
        for (String c : seek) {
            if (!def.partial() || !c.equals(def.partialColumn())) { // every entry of a partial index has its value
                seekSel *= stats.eq(c, q.eq().get(c));
            }
        }
        if (range != null) {
            seekSel *= stats.range(range, q.rangeFrom(), q.rangeTo());
        }
        List<String> indexFilter = new ArrayList<>();
        List<String> heapFilter = new ArrayList<>();
        double indexFilterSel = 1;
        for (String c : q.predicateColumns()) {
            if (seek.contains(c) || c.equals(range)) {
                continue;
            }
            if (def.partial() && c.equals(def.partialColumn())) {
                continue; // implied: every entry of the partial index has it
            }
            double s = c.equals(q.rangeColumn()) ? stats.range(c, q.rangeFrom(), q.rangeTo()) : stats.eq(c, q.eq().get(c));
            if (def.columns().contains(c) || def.include().contains(c) || c.equals("id")) {
                indexFilter.add(c);
                indexFilterSel *= s;
            } else {
                heapFilter.add(c);
            }
        }
        double indexRows = def.partial() ? rows * stats.eq(def.partialColumn(), def.partialValue()) : rows;
        double entries = Math.max(1, indexRows * seekSel);
        BPlusTree.Stats ts = idx.tree().stats();
        double perLeaf = ts.entries() > 0 && ts.leafPages() > 0 ? (double) ts.entries() / ts.leafPages()
                : ts.leafCapacity() * idx.tree().config().fillFactor();
        double leaves = Math.max(1, Math.ceil(entries / perLeaf));
        double total = cost.randomPage() + (leaves - 1) * cost.seqPage()
                + entries * (cost.cpuIndexTuple() + indexFilter.size() * cost.cpuOperator());
        double pages = (ts.height() - 1) + leaves;
        boolean only = def.covers(q.needed());
        if (!only) {
            double fetched = Math.max(1, entries * indexFilterSel);
            double scattered = heapPages * (1 - Math.exp(-fetched / heapPages));
            double clustered = Math.max(1, Math.ceil(seekSel * indexFilterSel * heapPages));
            double maxIo = scattered * cost.randomPage();
            double minIo = cost.randomPage() + (clustered - 1) * cost.seqPage();
            double c = stats.correlation(def.columns().get(0));
            double c2 = c * c;
            total += maxIo + c2 * (minIo - maxIo);
            total += fetched * (cost.cpuTuple() + heapFilter.size() * cost.cpuOperator());
            pages += scattered + c2 * (clustered - scattered);
        }
        return new Plan(only ? Plan.Kind.INDEX_ONLY_SCAN : Plan.Kind.INDEX_SCAN, def.name(), seek, range, indexFilter,
                heapFilter, outRows, entries, pages, total);
    }
}
