package com.tutorials.degradation.model;

/**
 * The outcome of one page render.
 *
 * @author Animesh Kumar Dubey
 */
public enum PageStatus {
    /** Every component live and the site writable. */
    FULL,
    /** Served, with at least one component from a fallback (or the site read-only). */
    DEGRADED,
    /** Not served: the catalogue had no fallback left, or the budget ran out in the queue. */
    FAILED
}
