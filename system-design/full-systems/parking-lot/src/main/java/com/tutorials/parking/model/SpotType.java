package com.tutorials.parking.model;

import java.util.Locale;

/**
 * The kinds of parking spot. The order is the order in which counts are listed everywhere
 * (display boards, metrics, golden files).
 *
 * @author Animesh Kumar Dubey
 */
public enum SpotType {
    /** Narrow bay for motorcycles and scooters. */
    MOTORCYCLE,
    /** Standard car bay. */
    COMPACT,
    /** Long or wide bay for vans and pickups. */
    LARGE,
    /** Car bay with a charger; only electric vehicles may use it. */
    EV,
    /** Wide bay near the lifts; only vehicles with an accessibility permit may use it. */
    ACCESSIBLE;

    /** @return lower-case name used in JSON and metric labels */
    public String label() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * Parses a label case-insensitively.
     *
     * @param s for example {@code "ev"}
     * @return the type
     * @throws IllegalArgumentException for an unknown type
     */
    public static SpotType parse(String s) {
        try {
            return valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("unknown spot type " + s);
        }
    }
}
