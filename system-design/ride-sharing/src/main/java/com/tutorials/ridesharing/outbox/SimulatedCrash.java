package com.tutorials.ridesharing.outbox;

/**
 * Thrown at an injected crash point: the process "dies" there. Whatever the database
 * committed survives; everything held only in memory is gone.
 *
 * @author Animesh Kumar Dubey
 */
public final class SimulatedCrash extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * @param where the crash point
     */
    public SimulatedCrash(String where) {
        super("simulated crash " + where);
    }
}
