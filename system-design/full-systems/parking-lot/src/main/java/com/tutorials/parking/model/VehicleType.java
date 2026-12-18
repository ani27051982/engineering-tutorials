package com.tutorials.parking.model;

import java.util.Locale;

/**
 * Vehicle sizes. Whether a vehicle is electric or carries an accessibility permit is a flag on
 * {@link Vehicle}, not a size.
 *
 * @author Animesh Kumar Dubey
 */
public enum VehicleType {
    /** Motorcycle or scooter. */
    MOTORCYCLE,
    /** Ordinary car. */
    CAR,
    /** Van or pickup: needs a large bay. */
    VAN;

    /** @return lower-case name */
    public String label() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * Parses a label case-insensitively.
     *
     * @param s for example {@code "car"}
     * @return the type
     * @throws IllegalArgumentException for an unknown type
     */
    public static VehicleType parse(String s) {
        try {
            return valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("unknown vehicle type " + s);
        }
    }
}
