package com.tutorials.indexing.support;

/**
 * Deterministic 64-bit hashing for Bloom filters, shard slots and hashed key prefixes.
 *
 * <p>{@link #fmix64} is the MurmurHash3 finaliser: every input bit affects every output bit, so
 * consecutive ids (1, 2, 3, ...) land on unrelated slots. The same function is used everywhere,
 * so the examples and the tests agree on where a key lives.
 *
 * @author Animesh Kumar Dubey
 */
public final class Hashing {

    private Hashing() {
    }

    /**
     * MurmurHash3 fmix64.
     *
     * @param k any value
     * @return a well-mixed 64-bit hash
     */
    public static long fmix64(long k) {
        k ^= k >>> 33;
        k *= 0xff51afd7ed558ccdL;
        k ^= k >>> 33;
        k *= 0xc4ceb9fe1a85ec53L;
        k ^= k >>> 33;
        return k;
    }

    /**
     * Hash of several values (order matters).
     *
     * @param parts the values
     * @return a 64-bit hash
     */
    public static long hash(long... parts) {
        long h = 0x9e3779b97f4a7c15L;
        for (long p : parts) {
            h = fmix64(h ^ p) + 0x632be59bd9b4e019L;
        }
        return fmix64(h);
    }

    /**
     * Maps a value to one of {@code n} buckets with no bias worth measuring.
     *
     * @param value the value (hashed first)
     * @param n     number of buckets
     * @return 0 to n - 1
     */
    public static int bucket(long value, int n) {
        return (int) Long.remainderUnsigned(fmix64(value), n);
    }
}
