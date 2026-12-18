package com.tutorials.parking.model;

/**
 * The mutable part of a spot, as one immutable value so that it can be swapped atomically
 * (compare-and-set on the reference). In a database this is the row
 * {@code spots(site_id, spot_id, state, holder, version)} and the CAS is
 * {@code UPDATE spots SET state=?, holder=?, version=version+1 WHERE spot_id=? AND version=?}.
 *
 * @param state   current state
 * @param holder  ticket id (occupied), reservation id or gate lease (held), reason (out of
 *                service); null when free
 * @param version bumped on every change
 * @author Animesh Kumar Dubey
 */
public record SpotSlot(SpotState state, String holder, long version) {

    /** The initial value of every spot. */
    public static final SpotSlot INITIAL = new SpotSlot(SpotState.FREE, null, 0);

    /**
     * The next value of this slot.
     *
     * @param state  new state
     * @param holder new holder
     * @return a slot with the version bumped
     */
    public SpotSlot next(SpotState state, String holder) {
        return new SpotSlot(state, holder, version + 1);
    }
}
