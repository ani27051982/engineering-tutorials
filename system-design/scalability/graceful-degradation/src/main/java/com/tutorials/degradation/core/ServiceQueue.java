package com.tutorials.degradation.core;

import java.util.ArrayList;
import java.util.List;

/**
 * A shared resource with a fixed throughput (a database shard): work units arrive, are
 * served in order at {@code capacity} units per second, and each request waits for the
 * work ahead of it. Below capacity the wait is small; above it the backlog, and so every
 * caller's latency, grows without bound until load drops. Work already admitted is done
 * even if the caller has timed out and gone, which is exactly why a timeout alone does not
 * protect an overloaded database.
 *
 * @author Animesh Kumar Dubey
 */
public final class ServiceQueue {

    private final double unitsPerSecond;
    private long busyUntil;
    private double admitted;
    private final List<Double> unitsPerSecondSeen = new ArrayList<>();

    /**
     * @param unitsPerSecond throughput
     */
    public ServiceQueue(double unitsPerSecond) {
        if (unitsPerSecond <= 0) {
            throw new IllegalArgumentException("capacity must be > 0");
        }
        this.unitsPerSecond = unitsPerSecond;
    }

    /**
     * Admits work and returns how long it waits before being served.
     *
     * @param nowMicros current time
     * @param units     work units
     * @return wait in microseconds, plus the service time of the work itself
     */
    public synchronized long admit(long nowMicros, double units) {
        long start = Math.max(nowMicros, busyUntil);
        long service = Math.round(units / unitsPerSecond * 1e6);
        busyUntil = start + service;
        admitted += units;
        int second = (int) (nowMicros / 1_000_000);
        if (second >= 0 && second < 3_600) {
            while (unitsPerSecondSeen.size() <= second) {
                unitsPerSecondSeen.add(0.0);
            }
            unitsPerSecondSeen.set(second, unitsPerSecondSeen.get(second) + units);
        }
        return busyUntil - nowMicros;
    }

    /**
     * @param nowMicros current time
     * @return backlog in microseconds of work not yet served
     */
    public synchronized long backlogMicros(long nowMicros) {
        return Math.max(0, busyUntil - nowMicros);
    }

    /** @return throughput in units per second */
    public double unitsPerSecond() {
        return unitsPerSecond;
    }

    /** @return total units admitted */
    public synchronized double admitted() {
        return admitted;
    }

    /**
     * @param second whole second since time 0
     * @return offered load in that second as a fraction of capacity
     */
    public synchronized double utilisation(int second) {
        return second < unitsPerSecondSeen.size() ? unitsPerSecondSeen.get(second) / unitsPerSecond : 0;
    }
}
