package com.tutorials.writepolicies.policy;

import java.util.concurrent.locks.Lock;

/**
 * One request (or one piece of background work) written as a small state machine: each
 * {@link #step(long)} performs <b>one</b> atomic action against one component (a cache
 * node or the database) and returns how long the caller then waits before the next step.
 *
 * <p>This is the shape of the real code with the waiting made explicit. It lets one
 * implementation run three ways:
 * <ul>
 *   <li>to completion on a virtual clock ({@link Runner#virtual}: tests, examples);</li>
 *   <li>to completion on the wall clock, sleeping the modelled latency
 *       ({@link Runner#sleeping}: the HTTP service);</li>
 *   <li>interleaved with thousands of others by the discrete-event simulation, or step by
 *       step by a test that wants a precise race (read the old row, let a write commit and
 *       delete, then let the read put the old row into the cache).</li>
 * </ul>
 * Races in caching happen between round trips, so this is exactly the granularity that
 * matters.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class Operation {

    /** What the operation is. */
    public enum Kind { READ, WRITE, FLUSH, REFRESH, INVALIDATE }

    private final Kind kind;
    private final Lock membership;
    /** The item, or null for a flush. */
    protected final String key;
    private Outcome outcome;
    private int steps;

    /**
     * Creates the operation.
     *
     * @param kind       what it is
     * @param key        the item (null for a flush)
     * @param membership held (shared) during each step, so the ring never changes between
     *                   "who owns this key" and the call to that node; not held while the
     *                   operation waits between steps
     */
    protected Operation(Kind kind, String key, Lock membership) {
        this.kind = kind;
        this.key = key;
        this.membership = membership;
    }

    /**
     * Performs the next atomic action.
     *
     * @param now current time in microseconds
     * @return microseconds until the next step (or, if the operation is now done, until
     *         its caller has the answer)
     */
    public final long step(long now) {
        if (outcome != null) {
            throw new IllegalStateException("operation already finished");
        }
        steps++;
        membership.lock();
        try {
            return doStep(now);
        } finally {
            membership.unlock();
        }
    }

    /**
     * The policy-specific step.
     *
     * @param now current time
     * @return microseconds until the next step
     */
    protected abstract long doStep(long now);

    /**
     * Marks the operation finished.
     *
     * @param o its outcome
     */
    protected final void finish(Outcome o) {
        outcome = o;
    }

    /** @return true when finished */
    public final boolean done() {
        return outcome != null;
    }

    /** @return the outcome, or null while running */
    public final Outcome outcome() {
        return outcome;
    }

    /** @return the kind */
    public final Kind kind() {
        return kind;
    }

    /** @return the item, or null */
    public final String key() {
        return key;
    }

    /** @return steps taken */
    public final int steps() {
        return steps;
    }
}
