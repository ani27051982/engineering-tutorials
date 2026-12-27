package com.tutorials.degradation.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A shared resource with a fixed throughput (a database shard): work units arrive, are
 * served in order at {@code capacity} units per second, and each request waits for the
 * work ahead of it. Below capacity the wait is small; above it the backlog, and so every
 * caller's latency, grows without bound until load drops. Work already admitted is done
 * even if the caller has timed out and gone, which is exactly why a timeout alone does not
 * protect an overloaded database.
 *
 * <p>The simulation books some work ahead of time (a page's fallback query starts when its
 * calls have ended). The shard is idle until then, so the queue remembers that gap and work
 * that arrives earlier, and fits, is served in it instead of waiting behind the booking.
 *
 * @author Animesh Kumar Dubey
 */
public final class ServiceQueue {

    private final double unitsPerSecond;
    /** Gaps that ended this long before the latest arrival are forgotten: no work can still use them. */
    private static final long GAP_MEMORY_MICROS = 5_000_000;

    private long busyUntil;
    private final TreeMap<Long, Long> gaps = new TreeMap<>(); // end of an idle gap to its start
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
        long service = Math.round(units / unitsPerSecond * 1e6);
        long end = place(nowMicros, service);
        admitted += units;
        int second = (int) (nowMicros / 1_000_000);
        if (second >= 0 && second < 3_600) {
            while (unitsPerSecondSeen.size() <= second) {
                unitsPerSecondSeen.add(0.0);
            }
            unitsPerSecondSeen.set(second, unitsPerSecondSeen.get(second) + units);
        }
        return end - nowMicros;
    }

    /** Finds the first idle moment from {@code now} on that is long enough, and returns when the work ends. */
    private long place(long now, long service) {
        while (!gaps.isEmpty() && gaps.firstKey() < now - GAP_MEMORY_MICROS) {
            gaps.pollFirstEntry();
        }
        for (Map.Entry<Long, Long> gap : gaps.tailMap(now, false).entrySet()) {
            long from = Math.max(now, gap.getValue());
            long to = gap.getKey();
            if (from + service <= to) {
                long gapStart = gap.getValue();
                gaps.remove(to);
                if (from > gapStart) {
                    gaps.put(from, gapStart);
                }
                if (from + service < to) {
                    gaps.put(to, from + service);
                }
                return from + service;
            }
        }
        long from = Math.max(now, busyUntil);
        if (from > busyUntil) {
            gaps.put(from, busyUntil);
        }
        busyUntil = from + service;
        return busyUntil;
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
