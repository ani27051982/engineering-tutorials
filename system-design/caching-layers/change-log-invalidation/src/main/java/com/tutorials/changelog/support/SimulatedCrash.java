package com.tutorials.changelog.support;

/**
 * The process died here. Whoever catches it must throw the crashed object away and build a new
 * one, because everything it held in memory is gone.
 *
 * @author Animesh Kumar Dubey
 */
public final class SimulatedCrash extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the crash.
     *
     * @param step the last step that was reached
     */
    public SimulatedCrash(Enum<?> step) {
        super("crashed at " + step);
    }
}
