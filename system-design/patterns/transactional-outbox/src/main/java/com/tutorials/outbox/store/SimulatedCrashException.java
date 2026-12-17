package com.tutorials.outbox.store;

/**
 * Thrown where a simulated crash stops a component (the database in the middle of a
 * commit, a relay between publishing and marking rows sent). Anything not yet durable is
 * gone; recovery starts from what was.
 *
 * @author Animesh Kumar Dubey
 */
public class SimulatedCrashException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param where what was interrupted
     */
    public SimulatedCrashException(String where) {
        super("simulated crash: " + where);
    }
}
