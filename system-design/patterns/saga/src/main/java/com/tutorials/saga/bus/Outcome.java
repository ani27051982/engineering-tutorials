package com.tutorials.saga.bus;

/**
 * What a participant answered.
 *
 * @author Animesh Kumar Dubey
 */
public enum Outcome {
    /** Done (or already done: a replayed answer). */
    OK,
    /** A business refusal: out of stock, card declined, reservation already cancelled. Final. */
    REJECTED,
    /** A transient failure: nothing happened, try again later. */
    UNAVAILABLE
}
