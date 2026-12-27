package com.tutorials.ridesharing.location;

import com.tutorials.ridesharing.geo.Geohash;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Routes location pings to partitions by geo cell, splits hot cells and rebalances.
 *
 * <p>A ping is keyed by the driver's geohash cell at the <em>base precision</em> (5, about
 * 4.9 x 4.9 km at the equator, 4.9 x 3.0 km in Berlin): all drivers of one neighbourhood land on the same
 * partition, so a nearest-driver search usually reads one partition. A cell's partition
 * comes from an explicit table; a cell the table does not name falls back to
 * {@code FNV-1a(cell) mod partitions}. The table is what makes rebalancing possible without
 * moving every cell, as {@code hash mod N} would when N changes.
 *
 * <p>Cities are not uniform: a stadium, an airport or downtown at rush hour can hold a
 * large share of all drivers. {@link #split(String)} routes such a <em>hot</em> base cell by
 * its 32 children (one more geohash character) instead, and {@link #rebalance} moves a
 * few routing cells to bring the busiest partition close to the average.
 *
 * <p>Thread safety: methods are synchronized; lookups are cheap (two map reads).
 *
 * @author Animesh Kumar Dubey
 */
public final class CellPartitionMap {

    /**
     * Outcome of a rebalance.
     *
     * @param moved             routing cell to {@code [from, to]} partitions, sorted by cell
     * @param busiestShareBefore busiest partition's share of the load before
     * @param busiestShareAfter  and after
     */
    public record Rebalance(Map<String, int[]> moved, double busiestShareBefore, double busiestShareAfter) {
    }

    private final int basePrecision;
    private final int partitions;
    private final Map<String, Integer> table = new TreeMap<>();
    private final TreeSet<String> split = new TreeSet<>();

    /**
     * @param basePrecision geohash length of a routing cell (5 suits a city)
     * @param partitions    number of ingestion partitions
     */
    public CellPartitionMap(int basePrecision, int partitions) {
        if (basePrecision < 1 || basePrecision >= Geohash.MAX_PRECISION) {
            throw new IllegalArgumentException("basePrecision must be between 1 and " + (Geohash.MAX_PRECISION - 1));
        }
        if (partitions < 1) {
            throw new IllegalArgumentException("partitions must be >= 1");
        }
        this.basePrecision = basePrecision;
        this.partitions = partitions;
    }

    /**
     * The routing cell of a position's geohash: its base cell, or the child cell when the
     * base cell is split.
     *
     * @param geohash a geohash at least {@code basePrecision + 1} characters long
     * @return the routing cell
     */
    public synchronized String routingCell(String geohash) {
        if (geohash.length() <= basePrecision) {
            throw new IllegalArgumentException("need a geohash longer than " + basePrecision + " characters");
        }
        String base = geohash.substring(0, basePrecision);
        return split.contains(base) ? geohash.substring(0, basePrecision + 1) : base;
    }

    /**
     * @param geohash a fine geohash of the driver's position
     * @return the partition that owns it
     */
    public synchronized int partitionOf(String geohash) {
        String cell = routingCell(geohash);
        Integer p = table.get(cell);
        return p != null ? p : hashPartition(cell);
    }

    /**
     * Routes a hot base cell by its 32 children from now on. Each child starts on its
     * parent's partition (so nothing moves until a rebalance decides it should).
     *
     * @param baseCell a geohash of the base precision
     * @return the children
     */
    public synchronized List<String> split(String baseCell) {
        if (baseCell.length() != basePrecision) {
            throw new IllegalArgumentException("split takes a cell of " + basePrecision + " characters");
        }
        Geohash.decode(baseCell);
        int parent = table.containsKey(baseCell) ? table.remove(baseCell) : hashPartition(baseCell);
        split.add(baseCell);
        List<String> children = new ArrayList<>();
        for (char c : Geohash.BASE32.toCharArray()) {
            String child = baseCell + c;
            table.put(child, parent);
            children.add(child);
        }
        return children;
    }

    /**
     * Splits every base cell whose load share is above {@code threshold}.
     *
     * @param loadByFineCell ping counts by any geohash longer than the base precision
     * @param threshold      share of all pings, for example 0.15
     * @return the base cells split, sorted
     */
    public synchronized List<String> splitHot(Map<String, Long> loadByFineCell, double threshold) {
        Map<String, Long> base = new TreeMap<>();
        long total = 0;
        for (Map.Entry<String, Long> e : loadByFineCell.entrySet()) {
            base.merge(e.getKey().substring(0, basePrecision), e.getValue(), Long::sum);
            total += e.getValue();
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Long> e : base.entrySet()) {
            if (!split.contains(e.getKey()) && total > 0 && e.getValue() > threshold * total) {
                split(e.getKey());
                out.add(e.getKey());
            }
        }
        return out;
    }

    /**
     * Aggregates fine ping counts by the current routing cells.
     *
     * @param loadByFineCell ping counts by any geohash longer than the base precision
     * @return load per routing cell, sorted
     */
    public synchronized Map<String, Long> loadByRoutingCell(Map<String, Long> loadByFineCell) {
        Map<String, Long> out = new TreeMap<>();
        loadByFineCell.forEach((cell, n) -> out.merge(routingCell(cell), n, Long::sum));
        return out;
    }

    /**
     * Load per partition.
     *
     * @param loadByFineCell ping counts by fine geohash
     * @return an array indexed by partition
     */
    public synchronized long[] loadByPartition(Map<String, Long> loadByFineCell) {
        long[] load = new long[partitions];
        loadByFineCell.forEach((cell, n) -> load[partitionOf(cell)] += n);
        return load;
    }

    /**
     * Moves routing cells from the busiest to the least busy partition, one at a time,
     * while that lowers the busiest partition's load and it is above
     * {@code (1 + tolerance) x average}. Greedy, deterministic, and it moves few cells:
     * only cells of overloaded partitions ever move.
     *
     * @param loadByFineCell ping counts by fine geohash (the last measurement window)
     * @param tolerance      allowed imbalance, for example 0.10
     * @return what moved and the busiest share before and after
     */
    public synchronized Rebalance rebalance(Map<String, Long> loadByFineCell, double tolerance) {
        Map<String, Long> cells = loadByRoutingCell(loadByFineCell);
        long[] load = new long[partitions];
        Map<String, Integer> owner = new TreeMap<>();
        long total = 0;
        for (Map.Entry<String, Long> e : cells.entrySet()) {
            int p = partitionOfRoutingCell(e.getKey());
            owner.put(e.getKey(), p);
            load[p] += e.getValue();
            total += e.getValue();
        }
        double before = total == 0 ? 0 : (double) max(load) / total;
        double target = (1 + tolerance) * total / partitions;
        Map<String, int[]> moved = new TreeMap<>();
        for (int guard = 0; guard < cells.size(); guard++) {
            int hi = argMax(load);
            int lo = argMin(load);
            if (load[hi] <= target || hi == lo) {
                break;
            }
            // The cell whose move leaves the two partitions most even.
            long gap = load[hi] - load[lo];
            String best = null;
            long bestLoad = 0;
            for (Map.Entry<String, Integer> e : owner.entrySet()) {
                long n = cells.get(e.getKey());
                if (e.getValue() == hi && n > 0 && n < gap
                        && (best == null || Math.abs(gap - 2 * n) < Math.abs(gap - 2 * bestLoad))) {
                    best = e.getKey();
                    bestLoad = n;
                }
            }
            if (best == null) {
                break; // only one indivisible cell left there: split it instead
            }
            owner.put(best, lo);
            table.put(best, lo);
            load[hi] -= bestLoad;
            load[lo] += bestLoad;
            int[] fromTo = moved.get(best);
            moved.put(best, new int[] {fromTo == null ? hi : fromTo[0], lo});
        }
        double after = total == 0 ? 0 : (double) max(load) / total;
        return new Rebalance(moved, before, after);
    }

    /** @return the base cells routed by their children, sorted */
    public synchronized List<String> splitCells() {
        return List.copyOf(split);
    }

    /** @return the number of partitions */
    public int partitions() {
        return partitions;
    }

    /** @return the base precision */
    public int basePrecision() {
        return basePrecision;
    }

    private int partitionOfRoutingCell(String cell) {
        Integer p = table.get(cell);
        return p != null ? p : hashPartition(cell);
    }

    private int hashPartition(String cell) {
        return (int) Long.remainderUnsigned(fnv1a(cell), partitions);
    }

    /**
     * 32-bit FNV-1a, so the default placement is the same in every language and run.
     *
     * @param s the text
     * @return the hash as a non-negative long
     */
    public static long fnv1a(String s) {
        long h = 0x811c9dc5L;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h = (h * 0x01000193L) & 0xffffffffL;
        }
        return h;
    }

    private static long max(long[] a) {
        return a[argMax(a)];
    }

    private static int argMax(long[] a) {
        int best = 0;
        for (int i = 1; i < a.length; i++) {
            if (a[i] > a[best]) {
                best = i;
            }
        }
        return best;
    }

    private static int argMin(long[] a) {
        int best = 0;
        for (int i = 1; i < a.length; i++) {
            if (a[i] < a[best]) {
                best = i;
            }
        }
        return best;
    }
}
