package com.tutorials.indexing.planner;

import java.util.List;

/**
 * What ANALYZE learned about one column from a sample of rows.
 *
 * @param column      column name
 * @param distinct    estimated number of distinct values in the table
 * @param mcvValues   most common values
 * @param mcvFreqs    their frequencies (share of rows), same order
 * @param histogram   equi-depth histogram bounds over the sample (each bucket holds the same share)
 * @param correlation correlation between the column's order and the physical row order, -1 to 1
 * @author Animesh Kumar Dubey
 */
public record ColumnStats(String column, double distinct, List<Long> mcvValues, List<Double> mcvFreqs,
                          List<Long> histogram, double correlation) {

    /** @return the share of rows covered by the most common values */
    public double mcvTotal() {
        double s = 0;
        for (double f : mcvFreqs) {
            s += f;
        }
        return s;
    }
}
