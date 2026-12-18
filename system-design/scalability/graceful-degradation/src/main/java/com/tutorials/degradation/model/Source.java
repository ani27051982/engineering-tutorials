package com.tutorials.degradation.model;

import java.util.Locale;

/**
 * Where one component of a page came from, and how much of its value it keeps.
 *
 * @author Animesh Kumar Dubey
 */
public enum Source {
    /** The dependency answered in time. */
    LIVE(1.0),
    /** A cached copy within its staleness bound, marked as stale in the response. */
    STALE(1.0),
    /** An estimate from cached data (inventory), confirmed later (at checkout). */
    APPROXIMATE(0.9),
    /** A static default that is the same for everyone (top sellers, generic page). */
    STATIC(0.5),
    /** The widget is left out. */
    HIDDEN(0.0),
    /** Nothing to show and no fallback left (a critical component makes the page fail). */
    MISSING(0.0);

    private final double valueFraction;

    Source(double valueFraction) {
        this.valueFraction = valueFraction;
    }

    /** @return the fraction of the component's revenue share this source keeps */
    public double valueFraction() {
        return valueFraction;
    }

    /** @return the lower-case name */
    public String label() {
        return name().toLowerCase(Locale.ROOT);
    }
}
