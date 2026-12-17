package com.tutorials.outbox.support;

import java.nio.charset.StandardCharsets;

/**
 * A stable 64-bit FNV-1a hash. {@code String.hashCode} would also be stable, but its low
 * bits are poorly mixed for keys like {@code order-1}, {@code order-2}, so partitions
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
     * Maps a key to one of {@code n} buckets.
     *
     * @param key the key, for example an aggregate id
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
