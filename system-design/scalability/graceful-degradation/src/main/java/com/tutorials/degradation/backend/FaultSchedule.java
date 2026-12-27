package com.tutorials.degradation.backend;

import com.tutorials.degradation.model.Dependency;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The chaos schedule: a deterministic list of faults by time window. The simulation uses a
 * fixed list; the HTTP service adds and clears faults through {@code POST /faults}.
 * Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class FaultSchedule {

    /**
     * The combined effect of every fault that applies to one call.
     *
     * @param addLatencyMicros total extra latency
     * @param errorRate        highest error rate
     * @param hang             true if any fault hangs the call
     */
    public record Effect(long addLatencyMicros, double errorRate, boolean hang) {
        /** No fault. */
        public static final Effect NONE = new Effect(0, 0, false);
    }

    private final List<Fault> faults = new ArrayList<>();

    /** Creates an empty schedule. */
    public FaultSchedule() {
    }

    /**
     * @param faults initial faults
     */
    public FaultSchedule(List<Fault> faults) {
        this.faults.addAll(faults);
    }

    /**
     * @param f a fault to add
     */
    public synchronized void add(Fault f) {
        faults.add(f);
    }

    /**
     * Forgets the faults that are over, so a server that injects many keeps only the live ones.
     *
     * @param now current time
     */
    public synchronized void removeEnded(long now) {
        faults.removeIf(f -> f.toMicros() <= now);
    }

    /** Removes every fault. */
    public synchronized void clear() {
        faults.clear();
    }

    /**
     * @param region region
     * @param d      dependency
     * @param shard  shard
     * @param now    time
     * @return what applies to a call made now
     */
    public synchronized Effect effect(String region, Dependency d, int shard, long now) {
        long add = 0;
        double err = 0;
        boolean hang = false;
        boolean any = false;
        for (Fault f : faults) {
            if (f.matches(region, d, shard, now)) {
                any = true;
                add += f.addLatencyMicros();
                err = Math.max(err, f.errorRate());
                hang |= f.hang();
            }
        }
        return any ? new Effect(add, err, hang) : Effect.NONE;
    }

    /** @return the faults, oldest first */
    public synchronized List<Fault> all() {
        return new ArrayList<>(faults);
    }

    /** @return the faults as JSON-ready maps */
    public synchronized List<Map<String, Object>> describe() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Fault f : faults) {
            out.add(f.describe());
        }
        return out;
    }
}
