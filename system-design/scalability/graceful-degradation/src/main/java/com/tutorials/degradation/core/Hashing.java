package com.tutorials.degradation.core;

import java.nio.charset.StandardCharsets;

/**
 * Stable hashing (FNV-1a, 64 bit), the same on every JVM, so a SKU always lands on the same
 * shard and the worked examples never change.
 *
 * @author Animesh Kumar Dubey
 */
public final class Hashing {

    private Hashing() {
    }

    /**
     * @param s any string
     * @return its 64-bit FNV-1a hash
     */
    public static long fnv(String s) {
        long h = 0xcbf29ce484222325L;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x100000001b3L;
        }
        return h;
    }

    /**
     * @param sku    product id
     * @param shards number of shards
     * @return the shard that holds the SKU's rows
     */
    public static int shard(String sku, int shards) {
        return (int) Math.floorMod(fnv(sku), (long) shards);
    }
}
