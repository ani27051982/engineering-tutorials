package com.tutorials.writepolicies.sim;

/**
 * Failures injected into a simulation run: one cache node crashes, the failure detector
 * removes it from the ring later, and it restarts (empty) later still; the database fails
 * a small share of calls throughout.
 *
 * @param node                 the node that crashes, or null for none
 * @param crashAtMicros        crash time, from the start of the run
 * @param detectAfterMicros    detection delay after the crash
 * @param restartAtMicros      restart time, from the start of the run
 * @param dbFailureRate        share of database calls that fail
 * @author Animesh Kumar Dubey
 */
public record Faults(String node, long crashAtMicros, long detectAfterMicros, long restartAtMicros,
                     double dbFailureRate) {

    /** @return cache-2 crashes at 6 s, is detected at 6.5 s, restarts at 8 s; 0.1% of DB calls fail */
    public static Faults standard() {
        return new Faults("cache-2", 6_000_000, 500_000, 8_000_000, 0.001);
    }

    /** @return no failures */
    public static Faults none() {
        return new Faults(null, 0, 0, 0, 0);
    }
}
