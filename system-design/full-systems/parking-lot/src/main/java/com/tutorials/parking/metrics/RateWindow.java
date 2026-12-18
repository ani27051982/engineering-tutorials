package com.tutorials.parking.metrics;

/**
 * Events per minute over the last 60 seconds, in one-second buckets keyed by the clock's
 * second (so it works on a virtual clock too).
 *
 * @author Animesh Kumar Dubey
 */
public final class RateWindow {

    private final long[] seconds = new long[60];
    private final long[] counts = new long[60];

    /**
     * Counts one event.
     *
     * @param nowMillis when
     */
    public synchronized void add(long nowMillis) {
        long s = Math.floorDiv(nowMillis, 1000);
        int i = (int) Math.floorMod(s, 60);
        if (seconds[i] != s) {
            seconds[i] = s;
            counts[i] = 0;
        }
        counts[i]++;
    }

    /**
     * @param nowMillis now
     * @return events in the last 60 seconds
     */
    public synchronized long perMinute(long nowMillis) {
        long s = Math.floorDiv(nowMillis, 1000);
        long n = 0;
        for (int i = 0; i < 60; i++) {
            if (s - seconds[i] < 60 && s >= seconds[i]) {
                n += counts[i];
            }
        }
        return n;
    }
}
