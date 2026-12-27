package com.tutorials.writepolicies.sim;

/**
 * What the simulation sends: Poisson arrivals at {@code ratePerSec}, each a read with
 * probability {@code readFraction}, on {@code keys} items picked with Zipf skew
 * {@code zipfS} (item-1 is the hottest).
 *
 * @param name           label in tables
 * @param ratePerSec     requests per second
 * @param readFraction   share of reads, for example 0.95
 * @param keys           distinct items
 * @param zipfS          skew exponent
 * @param durationMicros how long requests arrive
 * @param seed           seed for arrivals and key choice
 * @author Animesh Kumar Dubey
 */
public record Workload(String name, double ratePerSec, double readFraction, int keys, double zipfS,
                       long durationMicros, long seed) {

    /** @return 95% reads, moderate skew (Zipf 0.9) */
    public static Workload readHeavy() {
        return new Workload("95/5", 5_000, 0.95, 10_000, 0.9, 10_000_000, 11);
    }

    /** @return 50% writes on hot keys (Zipf 1.1: item-1 alone gets about 15% of the requests) */
    public static Workload writeHeavyHotKeys() {
        return new Workload("50/50 hot", 5_000, 0.50, 10_000, 1.1, 10_000_000, 12);
    }
}
