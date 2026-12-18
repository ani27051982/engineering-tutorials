package com.tutorials.architectures.modules.orders;

/**
 * Stands in for the orders process dying in the middle of a checkout (tests and examples
 * only): everything in memory is gone, only what was committed to the database remains.
 *
 * @author Animesh Kumar Dubey
 */
public final class ProcessCrash extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the crash.
     *
     * @param message where it crashed
     */
    public ProcessCrash(String message) {
        super(message);
    }
}
