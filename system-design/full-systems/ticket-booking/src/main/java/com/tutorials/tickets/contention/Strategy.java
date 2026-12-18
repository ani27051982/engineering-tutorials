// Author: Animesh Kumar Dubey
package com.tutorials.tickets.contention;

/**
 * Four ways to hold seats, compared on one contended workload by {@link ContentionBench}.
 *
 * @author Animesh Kumar Dubey
 */
public enum Strategy {
    /**
     * {@code BEGIN; SELECT ... FROM show_seats WHERE ... FOR UPDATE} (row locks, taken in
     * seat order), check, {@code UPDATE status = 'HELD'}, {@code COMMIT}. Three round trips,
     * and the locks are held for two of them; anyone who wants a locked seat waits.
     */
    PESSIMISTIC_SORTED("pessimistic (FOR UPDATE, seat order)"),
    /** The same, but locking in the order the buyer clicked: two buyers deadlock. */
    PESSIMISTIC_CLICK_ORDER("pessimistic (FOR UPDATE, click order)"),
    /**
     * Read the rows with their version, then {@code UPDATE ... SET status = 'HELD', version =
     * version + 1 WHERE seat IN (...) AND version = ?} for all seats or none. No waiting;
     * a conflict is found after the read, one round trip late.
     */
    OPTIMISTIC("optimistic (version check)"),
    /**
     * {@code INSERT INTO seat_holds (show_id, seat_id, token, expires_at) VALUES ...} with a
     * unique key on (show_id, seat_id): one round trip, the database refuses duplicates.
     */
    HOLD_TABLE("hold table (UNIQUE show_id, seat_id)"),
    /**
     * The in-memory hold service: one atomic set-if-absent of every seat with a TTL on the
     * show's partition node (like a Redis Lua script), no database on the hold path.
     */
    IN_MEMORY("in-memory holds (SET NX PX, per show)");

    private final String label;

    Strategy(String label) {
        this.label = label;
    }

    /** @return the name in the tables */
    public String label() {
        return label;
    }
}
