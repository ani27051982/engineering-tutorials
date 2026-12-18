package com.tutorials.indexing.lsm;

import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.support.Hashing;

/**
 * A Bloom filter over the keys of one SSTable, kept in memory, so a point lookup can skip an
 * SSTable that certainly does not hold the key without reading any of its pages.
 *
 * <p>{@code bitsPerKey} bits per key and {@code k = round(bitsPerKey x ln 2)} hash functions give a
 * false-positive rate of about {@code (1 - e^(-k/bitsPerKey))^k}: about 0.8% at 10 bits per key
 * (RocksDB's usual setting), 1.6% at 8 and 9% at 5. A "maybe" that turns out wrong costs one
 * page read; a "no" is always right.
 *
 * <p>The k probe positions come from two hashes (Kirsch and Mitzenmacher double hashing):
 * {@code h1 + i x h2}.
 *
 * @author Animesh Kumar Dubey
 */
public final class BloomFilter {

    private final long[] bits;
    private final long m;
    private final int k;

    /**
     * Creates an empty filter sized for {@code expectedKeys}.
     *
     * @param expectedKeys keys that will be added
     * @param bitsPerKey   bits per key, at least 1
     */
    public BloomFilter(int expectedKeys, int bitsPerKey) {
        if (bitsPerKey < 1) {
            throw new IllegalArgumentException("bits per key must be >= 1");
        }
        this.m = Math.max(64, (long) expectedKeys * bitsPerKey);
        this.bits = new long[(int) ((m + 63) / 64)];
        this.k = Math.max(1, Math.min(16, (int) Math.round(bitsPerKey * Math.log(2))));
    }

    private static long h1(Key key) {
        return Hashing.hash(key.parts());
    }

    /**
     * Adds a key.
     *
     * @param key the key
     */
    public void add(Key key) {
        long a = h1(key);
        long b = Hashing.fmix64(a ^ 0x5bd1e9955bd1e995L) | 1;
        for (int i = 0; i < k; i++) {
            long bit = Long.remainderUnsigned(a + i * b, m);
            bits[(int) (bit >>> 6)] |= 1L << (bit & 63);
        }
    }

    /**
     * Whether the key may have been added.
     *
     * @param key the key
     * @return false only if it was certainly not added
     */
    public boolean mightContain(Key key) {
        long a = h1(key);
        long b = Hashing.fmix64(a ^ 0x5bd1e9955bd1e995L) | 1;
        for (int i = 0; i < k; i++) {
            long bit = Long.remainderUnsigned(a + i * b, m);
            if ((bits[(int) (bit >>> 6)] & (1L << (bit & 63))) == 0) {
                return false;
            }
        }
        return true;
    }

    /** @return hash functions used */
    public int hashes() {
        return k;
    }

    /** @return memory used, in bytes */
    public long bytes() {
        return bits.length * 8L;
    }

    /**
     * The textbook false-positive rate.
     *
     * @param bitsPerKey bits per key
     * @return {@code (1 - e^(-k/b))^k} with the k this class would choose
     */
    public static double expectedFalsePositiveRate(int bitsPerKey) {
        int k = Math.max(1, Math.min(16, (int) Math.round(bitsPerKey * Math.log(2))));
        return Math.pow(1 - Math.exp(-(double) k / bitsPerKey), k);
    }
}
