package com.tutorials.degradation.model;

/**
 * How much the product page needs a dependency.
 *
 * @author Animesh Kumar Dubey
 */
public enum Criticality {
    /** No page without it (after every fallback has been tried). */
    CRITICAL,
    /** The page renders without it, but nobody can buy (the buy box needs it). */
    PURCHASE,
    /** Nice to have: hide it, replace it with a default or serve it stale. */
    OPTIONAL,
    /** The write path (cart and checkout): when it is down the site goes read-only. */
    WRITE
}
