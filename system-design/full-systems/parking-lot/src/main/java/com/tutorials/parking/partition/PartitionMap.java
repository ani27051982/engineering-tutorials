package com.tutorials.parking.partition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Which partition (a site-service deployment with its own database) owns each site.
 *
 * <p>The partition key is the site id: a gate, a ticket, a payment and a reservation always
 * belong to one site, so every write is local to one partition and strongly consistent there,
 * and nothing needs a distributed transaction. Sites are placed on a consistent-hash ring
 * with virtual nodes, so adding a partition moves only about 1/N of the sites. Hash placement
 * ignores size, and garages are not equal (an airport has the spots of fifty small garages),
 * so big sites can be pinned: an override table wins over the ring, and
 * {@link #weighted} places sites by size instead of by hash.
 *
 * @author Animesh Kumar Dubey
 */
public final class PartitionMap {

    private final NavigableMap<Long, Integer> ring = new TreeMap<>();
    private final Map<String, Integer> pinned = new LinkedHashMap<>();
    private final int vnodes;
    private int partitions;

    /**
     * @param partitions initial partitions
     * @param vnodes     virtual nodes per partition (more: smoother spread)
     */
    public PartitionMap(int partitions, int vnodes) {
        this.vnodes = vnodes;
        for (int p = 0; p < partitions; p++) {
            addPartition();
        }
    }

    /** @return the number of the partition added */
    public synchronized int addPartition() {
        int p = partitions++;
        for (int v = 0; v < vnodes; v++) {
            ring.put(hash("p" + p + "#v" + v), p);
        }
        return p;
    }

    /**
     * Pins a site to a partition (an override wins over the ring).
     *
     * @param siteId    site
     * @param partition partition
     */
    public synchronized void pin(String siteId, int partition) {
        pinned.put(siteId, partition);
    }

    /**
     * @param siteId site
     * @return owning partition
     */
    public synchronized int partitionOf(String siteId) {
        Integer p = pinned.get(siteId);
        if (p != null) {
            return p;
        }
        Map.Entry<Long, Integer> e = ring.ceilingEntry(hash(siteId));
        return (e == null ? ring.firstEntry() : e).getValue();
    }

    /** @return partitions */
    public synchronized int partitions() {
        return partitions;
    }

    /**
     * Places sites by size: biggest first onto the least loaded partition (greedy bin packing).
     *
     * @param weights    site to weight (spots, or expected requests per second)
     * @param partitions partitions
     * @return site to partition
     */
    public static Map<String, Integer> weighted(Map<String, Long> weights, int partitions) {
        long[] load = new long[partitions];
        List<Map.Entry<String, Long>> sites = new ArrayList<>(weights.entrySet());
        sites.sort(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()));
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Long> s : sites) {
            int best = 0;
            for (int p = 1; p < partitions; p++) {
                if (load[p] < load[best]) {
                    best = p;
                }
            }
            load[best] += s.getValue();
            out.put(s.getKey(), best);
        }
        return out;
    }

    /**
     * A stable 64-bit hash (FNV-1a with a final mix), the same on every machine and JVM.
     *
     * @param s text
     * @return hash
     */
    public static long hash(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        return h;
    }
}
