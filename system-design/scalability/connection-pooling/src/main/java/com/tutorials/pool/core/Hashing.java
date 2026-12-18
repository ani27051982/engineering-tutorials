// Author: Animesh Kumar Dubey
package com.tutorials.pool.core;

import java.nio.charset.StandardCharsets;

/**
 * FNV-1a 64-bit: a small, stable hash so that a key routes to the same slot on every run
 * and every machine (unlike {@code String.hashCode}-based schemes that can change).
 *
 * @author Animesh Kumar Dubey
 */
public final class Hashing {

    private Hashing() {
    }

    /**
     * @param key any string
     * @return a non-negative 63-bit hash
     */
    public static long hash(String key) {
        long h = 0xcbf29ce484222325L;
        for (byte b : key.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x100000001b3L;
        }
        return h & Long.MAX_VALUE;
    }

    /**
     * @param key   any string
     * @param slots number of slots
     * @return the slot of the key
     */
    public static int slot(String key, int slots) {
        return (int) (hash(key) % slots);
    }
}
