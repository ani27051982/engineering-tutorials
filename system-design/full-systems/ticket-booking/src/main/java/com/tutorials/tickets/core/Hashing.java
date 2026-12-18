// Author: Animesh Kumar Dubey
package com.tutorials.tickets.core;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Stable hashes, the same on every machine and every run (unlike {@code String.hashCode}
 * mixed with a random seed, or object identity).
 *
 * <ul>
 *   <li>{@link #partition}: which hold partition a show id belongs to;</li>
 *   <li>{@link #rendezvous}: which live hold node should own a partition
 *       (highest random weight hashing: when an instance leaves, only its partitions
 *       move; when it comes back, only those move back);</li>
 *   <li>{@link #assign}: the same, with a cap of {@code ceil(partitions / instances)} per
 *       instance, because plain rendezvous over few partitions is lumpy (32 partitions
 *       over 4 instances came out 4, 6, 11, 11);</li>
 *   <li>{@link #unit}: a deterministic number in [0, 1) per key, used where an outcome
 *       must be the same on every retry (a card that is declined stays declined).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class Hashing {

    private Hashing() {
    }

    /**
     * 64-bit FNV-1a followed by a SplitMix64 finaliser (FNV alone mixes the last bytes poorly).
     *
     * @param s text
     * @return the hash
     */
    public static long hash(String s) {
        long h = 0xcbf29ce484222325L;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            h ^= (b & 0xff);
            h *= 0x100000001b3L;
        }
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        h *= 0xc4ceb9fe1a85ec53L;
        h ^= h >>> 33;
        return h;
    }

    /**
     * @param key        the partition key (a show id)
     * @param partitions number of partitions
     * @return the partition, 0 to partitions - 1
     */
    public static int partition(String key, int partitions) {
        return (int) Math.floorMod(hash(key), (long) partitions);
    }

    /**
     * Highest-random-weight owner of a partition among the live instances.
     *
     * @param partition the partition
     * @param live      live instance ids (any order)
     * @return the winner, or null when nobody is alive
     */
    public static String rendezvous(int partition, List<String> live) {
        String best = null;
        long bestScore = 0;
        for (String id : live) {
            long score = hash(partition + "|" + id);
            if (best == null || Long.compareUnsigned(score, bestScore) > 0
                    || (score == bestScore && id.compareTo(best) < 0)) {
                best = id;
                bestScore = score;
            }
        }
        return best;
    }

    /**
     * Bounded-load rendezvous: each partition, in order, goes to the highest-ranked live
     * instance that still has room under {@code ceil(partitions / live)}. Every instance
     * computes the same table from the same member list, so they agree without talking.
     *
     * @param partitions number of partitions
     * @param live       live instance ids
     * @return owner per partition (null entries when nobody is alive)
     */
    public static String[] assign(int partitions, List<String> live) {
        String[] owner = new String[partitions];
        if (live.isEmpty()) {
            return owner;
        }
        int cap = (partitions + live.size() - 1) / live.size();
        java.util.Map<String, Integer> load = new java.util.HashMap<>();
        for (int p = 0; p < partitions; p++) {
            List<String> ranked = new java.util.ArrayList<>(live);
            int part = p;
            ranked.sort((a, b) -> {
                int c = Long.compareUnsigned(hash(part + "|" + b), hash(part + "|" + a));
                return c != 0 ? c : a.compareTo(b);
            });
            for (String id : ranked) {
                if (load.getOrDefault(id, 0) < cap) {
                    owner[p] = id;
                    load.merge(id, 1, Integer::sum);
                    break;
                }
            }
        }
        return owner;
    }

    /**
     * @param salt a seed or purpose, so two uses of the same key are independent
     * @param key  the key
     * @return a number in [0, 1), always the same for the same salt and key
     */
    public static double unit(long salt, String key) {
        return (hash(salt + ":" + key) >>> 11) * 0x1.0p-53;
    }
}
