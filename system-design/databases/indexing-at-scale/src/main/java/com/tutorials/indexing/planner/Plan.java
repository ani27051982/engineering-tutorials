package com.tutorials.indexing.planner;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One way to run a query, with the planner's estimates.
 *
 * @param kind          sequential scan, index scan or index-only scan
 * @param index         the index, or null for a sequential scan
 * @param seekColumns   leading index columns matched by equality (the seek prefix)
 * @param rangeColumn   index column after the prefix matched by the range, or null
 * @param indexFilter   other predicates checked on the index entry (no heap read needed)
 * @param heapFilter    predicates checked on the heap row
 * @param estimatedRows rows the query returns
 * @param estimatedEntries index entries read
 * @param estimatedPages pages read (index leaves and heap pages)
 * @param cost          total estimated cost in {@link CostModel} units
 * @author Animesh Kumar Dubey
 */
public record Plan(Kind kind, String index, List<String> seekColumns, String rangeColumn, List<String> indexFilter,
                   List<String> heapFilter, double estimatedRows, double estimatedEntries, double estimatedPages,
                   double cost) {

    /** The three access paths. */
    public enum Kind {
        /** Read every heap page in order. */
        SEQ_SCAN("SeqScan"),
        /** Seek in an index, then read each matching row's heap page. */
        INDEX_SCAN("IndexScan"),
        /** Seek in an index that holds every needed column: no heap pages at all. */
        INDEX_ONLY_SCAN("IndexOnlyScan");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        /** @return the EXPLAIN name */
        public String label() {
            return label;
        }
    }

    /** @return a short name such as {@code IndexOnlyScan(orders_user_created)} */
    public String name() {
        return index == null ? kind.label() : kind.label() + "(" + index + ")";
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    /** @return the plan as EXPLAIN-like JSON data */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("plan", kind.label());
        if (index != null) {
            m.put("index", index);
            m.put("seek", seekColumns);
            if (rangeColumn != null) {
                m.put("range", rangeColumn);
            }
            if (!indexFilter.isEmpty()) {
                m.put("indexFilter", indexFilter);
            }
        }
        if (!heapFilter.isEmpty()) {
            m.put("filter", heapFilter);
        }
        m.put("estimatedRows", round(estimatedRows));
        if (index != null) {
            m.put("estimatedIndexEntries", round(estimatedEntries));
        }
        m.put("estimatedPages", round(estimatedPages));
        m.put("cost", round(cost));
        return m;
    }
}
