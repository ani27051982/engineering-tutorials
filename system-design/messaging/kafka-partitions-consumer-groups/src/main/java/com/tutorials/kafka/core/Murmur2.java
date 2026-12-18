package com.tutorials.kafka.core;

import java.nio.charset.StandardCharsets;

/**
 * The 32-bit murmur2 hash that the Java Kafka client's default partitioner applies to the
 * serialised key: {@code partition = (murmur2(keyBytes) & 0x7fffffff) % numPartitions}.
 * Written out here (same seed and mixing steps as the published algorithm) so that the
 * lesson can show which partition a key lands on, and what adding partitions does to it.
 *
 * @author Animesh Kumar Dubey
 */
public final class Murmur2 {

    private Murmur2() {
    }

    /**
     * @param data bytes to hash
     * @return the 32-bit hash
     */
    public static int hash(byte[] data) {
        int length = data.length;
        final int m = 0x5bd1e995;
        final int r = 24;
        int h = 0x9747b28c ^ length;
        int length4 = length / 4;
        for (int i = 0; i < length4; i++) {
            int i4 = i * 4;
            int k = (data[i4] & 0xff) + ((data[i4 + 1] & 0xff) << 8) + ((data[i4 + 2] & 0xff) << 16)
                    + ((data[i4 + 3] & 0xff) << 24);
            k *= m;
            k ^= k >>> r;
            k *= m;
            h *= m;
            h ^= k;
        }
        int tail = length & ~3;
        switch (length % 4) {
            case 3:
                h ^= (data[tail + 2] & 0xff) << 16;
                // fall through
            case 2:
                h ^= (data[tail + 1] & 0xff) << 8;
                // fall through
            case 1:
                h ^= data[tail] & 0xff;
                h *= m;
                break;
            default:
                break;
        }
        h ^= h >>> 13;
        h *= m;
        h ^= h >>> 15;
        return h;
    }

    /**
     * The default partitioner's choice for a key.
     *
     * @param key        record key (UTF-8)
     * @param partitions number of partitions
     * @return partition number
     */
    public static int partition(String key, int partitions) {
        return (hash(key.getBytes(StandardCharsets.UTF_8)) & 0x7fffffff) % partitions;
    }
}
