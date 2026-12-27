package com.tutorials.indexing.planner;

import com.tutorials.indexing.table.Row;
import com.tutorials.indexing.table.Schema;
import com.tutorials.indexing.table.Table;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Table statistics for the planner, as PostgreSQL's ANALYZE gathers them: the row and page
 * counts, and per column a distinct-value estimate, the most common values with their
 * frequencies, an equi-depth histogram and the physical-order correlation, all from a random
 * sample of rows.
 *
 * <p>Without statistics ({@link #none}) the planner falls back to PostgreSQL's default guesses:
 * an equality matches 0.5% of rows and a range one third (PostgreSQL's guess for a one-sided
 * range such as {@code amount > 100}; this lesson uses it for every range, where PostgreSQL would
 * guess 0.5% for one with two bounds). That is exactly when it picks an index
 * for {@code status = 'paid'} (70% of the table) and reads far more pages than a scan would.
 *
 * @author Animesh Kumar Dubey
 */
public final class Statistics {

    /** Default selectivity of {@code col = value} with no statistics (PostgreSQL DEFAULT_EQ_SEL). */
    public static final double DEFAULT_EQ = 0.005;
    /** Default selectivity of a range with no statistics (PostgreSQL DEFAULT_INEQ_SEL, its guess for a one-sided range). */
    public static final double DEFAULT_RANGE = 1.0 / 3.0;

    private final long rows;
    private final long heapPages;
    private final Map<String, ColumnStats> columns;
    private final int sampleSize;

    private Statistics(long rows, long heapPages, Map<String, ColumnStats> columns, int sampleSize) {
        this.rows = rows;
        this.heapPages = heapPages;
        this.columns = columns;
        this.sampleSize = sampleSize;
    }

    /**
     * No column statistics: only row and page counts (a table never analyzed).
     *
     * @param table the table
     * @return default-guess statistics
     */
    public static Statistics none(Table table) {
        return new Statistics(table.rowCount(), table.heapPageCount(), Map.of(), 0);
    }

    /**
     * Samples rows and computes column statistics.
     *
     * @param table      the table
     * @param sampleSize rows to sample (PostgreSQL samples 300 x the statistics target, 30,000 by default)
     * @param seed       random seed
     * @return the statistics
     */
    public static Statistics analyze(Table table, int sampleSize, long seed) {
        List<Row> all = table.rowsWithoutIo();
        long n = all.size();
        SplittableRandom rng = new SplittableRandom(seed);
        // Reservoir sample, then back into physical order for the correlation.
        int k = (int) Math.min(sampleSize, n);
        int[] picked = new int[k];
        for (int i = 0; i < n; i++) {
            if (i < k) {
                picked[i] = i;
            } else {
                int j = rng.nextInt(i + 1);
                if (j < k) {
                    picked[j] = i;
                }
            }
        }
        java.util.Arrays.sort(picked);
        List<Row> sample = new ArrayList<>(k);
        for (int p : picked) {
            sample.add(all.get(p));
        }
        Map<String, ColumnStats> cols = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        names.add("id");
        names.addAll(Schema.COLUMNS);
        for (String c : names) {
            cols.put(c, column(c, sample, n));
        }
        return new Statistics(n, table.heapPageCount(), cols, k);
    }

    private static ColumnStats column(String c, List<Row> sample, long tableRows) {
        int k = sample.size();
        Map<Long, Integer> counts = new HashMap<>();
        long[] values = new long[k];
        for (int i = 0; i < k; i++) {
            values[i] = sample.get(i).value(c);
            counts.merge(values[i], 1, Integer::sum);
        }
        // Distinct values: the Haas-Stokes "Duj1" estimator PostgreSQL uses, n*d / (n - f1 + f1*n/N).
        int d = counts.size();
        long f1 = counts.values().stream().filter(x -> x == 1).count();
        double distinct;
        if (k == 0) {
            distinct = 1;
        } else if (f1 == k) {
            distinct = tableRows; // every sampled value was unique: assume a key-like column
        } else {
            distinct = (double) k * d / (k - f1 + (double) f1 * k / tableRows);
            distinct = Math.max(d, Math.min(tableRows, distinct));
        }
        // Most common values. When the sample shows only a few distinct values, each seen at least
        // twice, all of them are kept (as PostgreSQL does); otherwise a value must be seen at least
        // twice, at least 1.25x the average count and in 1% of the sample.
        double avg = k / (double) d;
        boolean keepAll = d <= 10 && counts.values().stream().allMatch(x -> x >= 2);
        List<Map.Entry<Long, Integer>> common = new ArrayList<>(counts.entrySet());
        if (!keepAll) {
            common.removeIf(e -> e.getValue() < Math.max(2, 1.25 * avg) || e.getValue() < 0.01 * k);
        }
        common.sort(Map.Entry.<Long, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
        List<Long> mcv = new ArrayList<>();
        List<Double> freq = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : common.subList(0, Math.min(10, common.size()))) {
            mcv.add(e.getKey());
            freq.add(e.getValue() / (double) k);
        }
        // Equi-depth histogram: 20 buckets of equal row share.
        long[] sorted = values.clone();
        java.util.Arrays.sort(sorted);
        List<Long> bounds = new ArrayList<>();
        if (k > 0) {
            int buckets = Math.min(20, k);
            for (int b = 0; b <= buckets; b++) {
                bounds.add(sorted[(int) Math.min(k - 1, (long) b * (k - 1) / buckets)]);
            }
        }
        return new ColumnStats(c, distinct, mcv, freq, bounds, correlation(values));
    }

    /** Pearson correlation between sample position (physical order) and value rank (ties share their average rank). */
    private static double correlation(long[] values) {
        int k = values.length;
        if (k < 2) {
            return 0;
        }
        Integer[] order = new Integer[k];
        for (int i = 0; i < k; i++) {
            order[i] = i;
        }
        java.util.Arrays.sort(order, Comparator.comparingLong(i -> values[i]));
        double[] rank = new double[k];
        for (int r = 0; r < k;) {
            int end = r;
            while (end + 1 < k && values[order[end + 1]] == values[order[r]]) {
                end++;
            }
            double avgRank = (r + end) / 2.0;
            for (int j = r; j <= end; j++) {
                rank[order[j]] = avgRank;
            }
            r = end + 1;
        }
        double mean = (k - 1) / 2.0;
        double num = 0;
        double dx = 0;
        double dy = 0;
        for (int i = 0; i < k; i++) {
            num += (i - mean) * (rank[i] - mean);
            dx += (i - mean) * (i - mean);
            dy += (rank[i] - mean) * (rank[i] - mean);
        }
        return dx == 0 || dy == 0 ? 0 : num / Math.sqrt(dx * dy);
    }

    /** @return rows in the table when analyzed */
    public long rows() {
        return rows;
    }

    /** @return heap pages when analyzed */
    public long heapPages() {
        return heapPages;
    }

    /** @return whether column statistics exist */
    public boolean analyzed() {
        return !columns.isEmpty();
    }

    /** @return rows sampled */
    public int sampleSize() {
        return sampleSize;
    }

    /**
     * One column's statistics.
     *
     * @param column the column
     * @return its statistics, or null without ANALYZE
     */
    public ColumnStats column(String column) {
        return columns.get(column);
    }

    /**
     * Estimated share of rows with {@code column = value}.
     *
     * @param column the column
     * @param value  the value
     * @return 0 to 1
     */
    public double eq(String column, long value) {
        ColumnStats s = columns.get(column);
        if (s == null) {
            return column.equals("id") ? 1.0 / Math.max(1, rows) : DEFAULT_EQ;
        }
        int i = s.mcvValues().indexOf(value);
        if (i >= 0) {
            return s.mcvFreqs().get(i);
        }
        List<Long> h = s.histogram();
        if (!h.isEmpty() && (value < h.get(0) || value > h.get(h.size() - 1))) {
            return 1.0 / Math.max(1, rows); // outside everything sampled: about one row
        }
        double rest = s.distinct() - s.mcvValues().size();
        return Math.max(1.0 / Math.max(1, rows), (1 - s.mcvTotal()) / Math.max(1, rest));
    }

    /**
     * Estimated share of rows with {@code from <= column <= to}.
     *
     * @param column the column
     * @param from   lower bound, inclusive
     * @param to     upper bound, inclusive
     * @return 0 to 1
     */
    public double range(String column, long from, long to) {
        ColumnStats s = columns.get(column);
        if (s == null || s.histogram().size() < 2) {
            return DEFAULT_RANGE;
        }
        if (to < from) {
            return 0;
        }
        // "up to the largest long" means no upper bound; to + 1 would wrap round to the smallest one
        double below = to == Long.MAX_VALUE ? 1 : cdf(s.histogram(), to + 1);
        double sel = below - cdf(s.histogram(), from);
        return Math.max(1.0 / Math.max(1, rows), Math.min(1, sel));
    }

    /** Share of the sample strictly below {@code v}, interpolating inside a bucket. */
    private static double cdf(List<Long> h, long v) {
        int buckets = h.size() - 1;
        if (v <= h.get(0)) {
            return 0;
        }
        if (v > h.get(buckets)) {
            return 1;
        }
        for (int b = 0; b < buckets; b++) {
            long lo = h.get(b);
            long hi = h.get(b + 1);
            if (v <= hi) {
                // subtract as doubles: two values more than Long.MAX_VALUE apart would overflow
                double within = hi == lo ? 1 : ((double) v - lo) / ((double) hi - lo);
                return (b + within) / buckets;
            }
        }
        return 1;
    }

    /**
     * Physical-order correlation of a column (0 without statistics; 1 for the id).
     *
     * @param column the column
     * @return -1 to 1
     */
    public double correlation(String column) {
        ColumnStats s = columns.get(column);
        if (s == null) {
            return column.equals("id") ? 1 : 0;
        }
        return s.correlation();
    }
}
