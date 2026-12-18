package com.tutorials.architectures.modules.inventory;

/**
 * Answer to a reservation request.
 *
 * @author Animesh Kumar Dubey
 */
public enum ReserveResult {
    /** Every line is held for this reservation (also the answer to a repeated request). */
    RESERVED,
    /** At least one line had too few units; nothing is held. */
    INSUFFICIENT,
    /**
     * The reservation was already released (compensated) before this request arrived: a late
     * or duplicated reserve must not hold stock again, or the units leak.
     */
    ALREADY_RELEASED
}
