package com.tutorials.architectures.modules.inventory;

/**
 * Where a reservation is.
 *
 * @author Animesh Kumar Dubey
 */
public enum ReservationState {
    /** Units held, not yet sold. */
    RESERVED,
    /** Units sold (on hand decreased). */
    COMMITTED,
    /** Units given back, or a release that arrived before its reserve (a tombstone). */
    RELEASED,
    /** Refused for lack of stock. */
    REFUSED
}
