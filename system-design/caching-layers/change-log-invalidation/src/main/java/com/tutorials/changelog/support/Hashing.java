package com.tutorials.changelog.support;

import java.nio.charset.StandardCharsets;

/**
 * A stable 64-bit hash: FNV-1a, then the MurmurHash3 finalizer so that keys that differ only in
 * their last character still land far apart on the ring.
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
     * @return a 64-bit position (may be negative)
     */
    public static long position(String key) {
        long h = 0xcbf29ce484222325L;
        for (byte b : key.getBytes(StandardCharsets.UTF_8)) {
            h = (h ^ (b & 0xff)) * 0x100000001b3L;
        }
        h = (h ^ (h >>> 33)) * 0xff51afd7ed558ccdL;
        h = (h ^ (h >>> 33)) * 0xc4ceb9fe1a85ec53L;
        return h ^ (h >>> 33);
    }

    /**
     * Maps a key to one of {@code n} buckets, for example a log partition.
     *
     * @param key the key
     * @param n   number of buckets, at least 1
     * @return a bucket in {@code [0, n)}
     */
    public static int bucket(String key, int n) {
        return (int) Long.remainderUnsigned(position(key), n);
    }
}
