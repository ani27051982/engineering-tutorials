package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.support.VirtualClock;
import java.util.concurrent.locks.LockSupport;

/**
 * Runs an {@link Operation} to completion and reports its latency.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface Runner {

    /**
     * Result of a run.
     *
     * @param outcome the operation's outcome
     * @param micros  modelled latency (sum of step costs)
     */
    record Result(Outcome outcome, long micros) {
    }

    /**
     * Runs the operation.
     *
     * @param op the operation
     * @return its outcome and latency
     */
    Result run(Operation op);

    /**
     * Steps on a virtual clock, advancing it by each step's cost.
     *
     * @param clock the clock
     * @return the runner
     */
    static Runner virtual(VirtualClock clock) {
        return op -> {
            long total = 0;
            while (!op.done()) {
                long cost = op.step(clock.micros());
                clock.advance(cost);
                total += cost;
            }
            return new Result(op.outcome(), total);
        };
    }

    /**
     * Steps on the wall clock and sleeps each step's modelled cost, so the HTTP service
     * shows the latency of a real cache in front of a real database. Costs under
     * {@code minSleepMicros} are added to the reported latency without sleeping.
     *
     * @param clock          time source in microseconds
     * @param minSleepMicros smallest cost worth a sleep
     * @return the runner
     */
    static Runner sleeping(com.tutorials.writepolicies.support.TimeSource clock, long minSleepMicros) {
        return op -> {
            long total = 0;
            while (!op.done()) {
                long cost = op.step(clock.micros());
                if (cost >= minSleepMicros) {
                    LockSupport.parkNanos(cost * 1_000);
                }
                total += cost;
            }
            return new Result(op.outcome(), total);
        };
    }
}
