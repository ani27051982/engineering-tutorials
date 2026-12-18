package com.tutorials.parking.alloc;

/**
 * What an allocation attempt did.
 *
 * @param spot          the spot claimed, or -1 if none (full, or every candidate was taken)
 * @param attempts      writes tried (compare-and-set calls, or 1)
 * @param conflicts     writes that lost a race (the spot changed after it was read)
 * @param lockWaitNanos time spent waiting for floor locks
 * @author Animesh Kumar Dubey
 */
public record Allocation(int spot, int attempts, int conflicts, long lockWaitNanos) {

    /** @return whether a spot was claimed */
    public boolean ok() {
        return spot >= 0;
    }

    /**
     * @param attempts  writes tried
     * @param conflicts lost races
     * @param waitNanos lock wait
     * @return a failed allocation
     */
    public static Allocation none(int attempts, int conflicts, long waitNanos) {
        return new Allocation(-1, attempts, conflicts, waitNanos);
    }
}
