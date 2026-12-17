package com.tutorials.writepolicies.support;

import java.nio.charset.StandardCharsets;

/**
 * A stable 64-bit FNV-1a hash. {@code String.hashCode} would also be stable, but its low
 * bits are poorly mixed for keys like {@code item-1}, {@code item-2}, so ring positions
 * would be uneven; FNV-1a spreads them well and is identical in every language.
 *
 * @author Animesh Kumar Dubey
 */
public final class Hashing {

    private Hashing() {
    }

    /**
     * Hashes a key.
     *
     * @param key any string
     * @return a non-negative hash
     */
    public static long fnv1a(String key) {
        long h = 0xcbf29ce484222325L;
        for (byte b : key.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x100000001b3L;
        }
        return h & Long.MAX_VALUE;
    }

    /**
     * A ring position: FNV-1a followed by the MurmurHash3 64-bit finalizer. FNV-1a alone
     * leaves keys that differ only in their last characters ({@code item-101},
     * {@code item-102}) close together in the high bits, which is where a sorted ring
     * looks, so whole runs of keys would land on one node; the finalizer spreads every input
     * bit over every output bit.
     *
     * @param key any string
     * @return a 64-bit position (may be negative; the ring sorts signed longs)
     */
    public static long ringPosition(String key) {
        long h = fnv1a(key);
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        h *= 0xc4ceb9fe1a85ec53L;
        h ^= h >>> 33;
        return h;
    }

    /**
     * Maps a key to one of {@code n} buckets.
     *
     * @param key the key, for example an item id
     * @param n   number of buckets, at least 1
     * @return a bucket in {@code [0, n)}
     */
    public static int bucket(String key, int n) {
        if (n < 1) {
            throw new IllegalArgumentException("n must be >= 1");
        }
        return (int) (fnv1a(key) % n);
    }
}
