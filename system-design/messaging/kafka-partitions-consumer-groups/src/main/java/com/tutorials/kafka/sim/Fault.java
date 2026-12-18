package com.tutorials.kafka.sim;

/**
 * A scripted event in a simulation run.
 *
 * @param atMicros when
 * @param kind     what happens
 * @param target   broker id, or consumer index (0-based)
 * @author Animesh Kumar Dubey
 */
public record Fault(long atMicros, Kind kind, int target) {

    /** What can happen. */
    public enum Kind {
        /** The broker stops; the controller notices after the detection delay and moves leaders. */
        CRASH_BROKER,
        /** The broker comes back, truncates and catches up. */
        RESTART_BROKER,
        /** The consumer process dies without leaving the group (its session must expire). */
        CRASH_CONSUMER,
        /** A new consumer process joins in place of a crashed one. */
        RESTART_CONSUMER,
        /** An extra consumer joins the group (scale out). */
        ADD_CONSUMER
    }

    /**
     * @param ms   when, in milliseconds
     * @param kind what
     * @param target broker id or consumer index
     * @return the fault
     */
    public static Fault at(double ms, Kind kind, int target) {
        return new Fault(Math.round(ms * 1000), kind, target);
    }
}
