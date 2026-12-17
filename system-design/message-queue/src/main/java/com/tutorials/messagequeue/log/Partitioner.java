package com.tutorials.messagequeue.log;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Chooses the partition for a record (example 1).
 *
 * <p>Keyed records: {@code (murmur2(key) & 0x7fffffff) % partitions}, the same hash
 * and masking Kafka's Java producer uses for keyed records, so every record of one
 * key goes to one partition and stays in order. Changing the partition count changes
 * the mapping, which is why topics are rarely re-partitioned.
 *
 * <p>Records without a key carry no ordering promise, so they are spread round robin.
 * (Newer Kafka producers use a "sticky" partition per batch instead; round robin keeps
 * the example easy to predict.)
 *
 * @author Animesh Kumar Dubey
 */
public final class Partitioner {

    private final AtomicInteger nextUnkeyed = new AtomicInteger();

    /**
     * Picks a partition.
     *
     * @param key        optional record key
     * @param partitions number of partitions in the topic, at least 1
     * @return a partition in {@code [0, partitions)}
     */
    public int partition(String key, int partitions) {
        if (partitions < 1) {
            throw new IllegalArgumentException("partitions must be >= 1");
        }
        if (key == null) {
            return Math.floorMod(nextUnkeyed.getAndIncrement(), partitions);
        }
        return forKey(key, partitions);
    }

    /**
     * The keyed mapping on its own (stateless).
     *
     * @param key        record key
     * @param partitions number of partitions
     * @return the partition the key maps to
     */
    public static int forKey(String key, int partitions) {
        // Mask the sign bit instead of Math.abs: abs(Integer.MIN_VALUE) is still negative.
        return (murmur2(key.getBytes(StandardCharsets.UTF_8)) & 0x7fffffff) % partitions;
    }

    /**
     * 32-bit MurmurHash2 with Kafka's seed {@code 0x9747b28c}.
     *
     * @param data bytes to hash
     * @return the hash (may be negative)
     */
    public static int murmur2(byte[] data) {
        final int m = 0x5bd1e995;
        final int r = 24;
        int length = data.length;
        int h = 0x9747b28c ^ length;
        int blocks = length / 4;
        for (int i = 0; i < blocks; i++) {
            int i4 = i * 4;
            int k = (data[i4] & 0xff) | ((data[i4 + 1] & 0xff) << 8)
                    | ((data[i4 + 2] & 0xff) << 16) | ((data[i4 + 3] & 0xff) << 24);
            k *= m;
            k ^= k >>> r;
            k *= m;
            h *= m;
            h ^= k;
        }
        // The 1-3 leftover bytes, mixed in the same order as the reference's fall-through switch.
        int tail = length & ~3;
        int rest = length % 4;
        if (rest == 3) {
            h ^= (data[tail + 2] & 0xff) << 16;
        }
        if (rest >= 2) {
            h ^= (data[tail + 1] & 0xff) << 8;
        }
        if (rest >= 1) {
            h ^= data[tail] & 0xff;
            h *= m;
        }
        h ^= h >>> 13;
        h *= m;
        h ^= h >>> 15;
        return h;
    }
}
