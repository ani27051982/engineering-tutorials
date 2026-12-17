package com.tutorials.writepolicies.sim;

import com.tutorials.writepolicies.policy.Operation;
import com.tutorials.writepolicies.support.VirtualClock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Runs several operations concurrently on a virtual clock: each step is scheduled after
 * the previous step's cost, so their steps interleave as round trips do. The examples and
 * tests use it for small concurrent scenarios (twenty readers missing one cold key at
 * once); {@link Simulation} does the same at scale.
 *
 * @author Animesh Kumar Dubey
 */
public final class Scheduler {

    private record Event(long at, long seq, Operation op) {
    }

    private final VirtualClock clock;
    private final PriorityQueue<Event> queue = new PriorityQueue<>(
            (a, b) -> a.at() != b.at() ? Long.compare(a.at(), b.at()) : Long.compare(a.seq(), b.seq()));
    private final Map<Operation, long[]> times = new LinkedHashMap<>();
    private long seq;

    /**
     * Creates a scheduler.
     *
     * @param clock the clock it moves
     */
    public Scheduler(VirtualClock clock) {
        this.clock = clock;
    }

    /**
     * Starts an operation after a delay.
     *
     * @param op          the operation
     * @param delayMicros microseconds from now
     * @return the operation
     */
    public Operation start(Operation op, long delayMicros) {
        long at = clock.micros() + delayMicros;
        times.put(op, new long[] {at, -1});
        queue.add(new Event(at, seq++, op));
        return op;
    }

    /**
     * Runs until every started operation has finished.
     *
     * @return the operations in start order
     */
    public List<Operation> runAll() {
        while (!queue.isEmpty()) {
            Event e = queue.poll();
            if (e.at() > clock.micros()) {
                clock.set(e.at());
            }
            long cost = e.op().step(clock.micros());
            if (e.op().done()) {
                times.get(e.op())[1] = clock.micros() + cost;
            } else {
                queue.add(new Event(clock.micros() + cost, seq++, e.op()));
            }
        }
        long last = clock.micros();
        for (long[] t : times.values()) {
            last = Math.max(last, t[1]);
        }
        clock.set(last);
        return new ArrayList<>(times.keySet());
    }

    /**
     * @param op a finished operation
     * @return its latency in microseconds
     */
    public long latency(Operation op) {
        long[] t = times.get(op);
        return t[1] - t[0];
    }
}
