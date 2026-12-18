package com.tutorials.parking.model;

import java.util.Locale;

/**
 * The state of one spot. Only {@link #FREE} spots may be allocated.
 *
 * @author Animesh Kumar Dubey
 */
public enum SpotState {
    /** Nobody holds it. */
    FREE,
    /** Held for a reservation or leased to a gate for offline use. */
    HELD,
    /** A ticket is parked in it. */
    OCCUPIED,
    /** Blocked: maintenance, or a sensor sees a car the system did not put there. */
    OUT_OF_SERVICE;

    /** @return lower-case name */
    public String label() {
        return name().toLowerCase(Locale.ROOT);
    }
}
