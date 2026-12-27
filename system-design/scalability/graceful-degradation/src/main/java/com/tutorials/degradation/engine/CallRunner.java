package com.tutorials.degradation.engine;

import com.tutorials.degradation.model.Dependency;
import java.util.List;

/**
 * Runs a page's dependency calls. Two implementations share all the page logic: one on a
 * virtual clock for the simulation and worked examples ({@link VirtualCalls}), one on real
 * threads for the HTTP service ({@link RealCalls}).
 *
 * @author Animesh Kumar Dubey
 */
public interface CallRunner {

    /** How a call ended. */
    enum Kind {
        /** Answered in time. */
        OK,
        /** Failed fast. */
        ERROR,
        /** No answer within its timeout (or the page budget). */
        TIMEOUT
    }

    /**
     * One call to make.
     *
     * @param dependency     dependency
     * @param timeoutMicros  its own timeout (very large when per-call timeouts are off)
     * @param deadlineMicros absolute time by which the page must stop waiting for any call
     * @param breakerKey     its breaker key (null when breakers are off)
     */
    record Call(Dependency dependency, long timeoutMicros, long deadlineMicros, String breakerKey) {

        /**
         * @param startMicros when the call starts
         * @return when the caller stops waiting for it: its own timeout or the page's deadline,
         *         whichever comes first
         */
        public long giveUpAt(long startMicros) {
            return Math.min(startMicros + timeoutMicros, deadlineMicros);
        }
    }

    /**
     * What a call did.
     *
     * @param call       the call
     * @param kind       ok, error or timeout
     * @param value      the answer when ok
     * @param sentMicros when an ok call was sent (0 otherwise). The dependency read its answer after
     *                   that, so an age counted from here never makes the answer look too fresh
     * @param endMicros  when the caller stopped waiting for it
     */
    record Outcome(Call call, Kind kind, Object value, long sentMicros, long endMicros) {
    }

    /**
     * Makes the calls (in parallel unless configured otherwise) and waits for each until
     * its own timeout.
     *
     * @param req         the page request
     * @param shard       database shard of the SKU
     * @param calls       calls to make
     * @param startMicros when they start
     * @return one outcome per call, in the same order
     */
    List<Outcome> run(PageRequest req, int shard, List<Call> calls, long startMicros);

    /**
     * Lets time pass (a fallback that does work of its own).
     *
     * @param fromMicros     when it starts
     * @param durationMicros how long it takes
     * @return when it ends
     */
    long elapse(long fromMicros, long durationMicros);
}
