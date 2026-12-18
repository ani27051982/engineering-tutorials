package com.tutorials.kafka.producer;

import com.tutorials.kafka.core.Murmur2;
import java.util.HashMap;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Chooses a partition for each record.
 *
 * <ul>
 *   <li>With a key: {@code murmur2(key) % partitions}, so every record of a key goes to one
 *       partition and stays in order there (as long as the partition count does not change).</li>
 *   <li>Without a key, {@link NullKeys#STICKY}: stick to one partition until its batch is
 *       closed, then pick another at random. Batches fill up, so there are fewer, bigger
 *       requests. {@link NullKeys#ROUND_ROBIN} spreads record by record, which splits the
 *       same traffic into many small batches.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class Partitioner {

    /** Strategy for records without a key. */
    public enum NullKeys {
        /** One partition per batch. */
        STICKY,
        /** Next partition for every record. */
        ROUND_ROBIN
    }

    private final NullKeys nullKeys;
    private final SplittableRandom random;
    private final Map<String, Integer> sticky = new HashMap<>();
    private final Map<String, Integer> roundRobin = new HashMap<>();

    /**
     * @param nullKeys strategy for records without a key
     * @param seed     random seed (sticky choices)
     */
    public Partitioner(NullKeys nullKeys, long seed) {
        this.nullKeys = nullKeys;
        this.random = new SplittableRandom(seed);
    }

    /**
     * @param topic      topic
     * @param key        key or null
     * @param partitions partition count
     * @return the partition
     */
    public int partition(String topic, String key, int partitions) {
        if (key != null) {
            return Murmur2.partition(key, partitions);
        }
        if (nullKeys == NullKeys.ROUND_ROBIN) {
            int next = roundRobin.merge(topic, 1, Integer::sum) - 1;
            return Math.floorMod(next, partitions);
        }
        Integer p = sticky.get(topic);
        if (p == null || p >= partitions) {
            p = random.nextInt(partitions);
            sticky.put(topic, p);
        }
        return p;
    }

    /**
     * The batch of the sticky partition was closed: move on to another partition.
     *
     * @param topic      topic
     * @param closed     the partition whose batch closed
     * @param partitions partition count
     */
    public void onBatchClosed(String topic, int closed, int partitions) {
        Integer p = sticky.get(topic);
        if (p == null || p != closed) {
            return;
        }
        if (partitions == 1) {
            return;
        }
        int next = random.nextInt(partitions - 1);
        sticky.put(topic, next >= closed ? next + 1 : next);
    }
}
