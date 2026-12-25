package com.tutorials.controlplane.support;

/**
 * The process "died" here. It is an {@link Error}, so that no error handling of the code under
 * test can catch it: a dead process does not clean up.
 *
 * @author Animesh Kumar Dubey
 */
public final class SimulatedCrash extends Error {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the crash.
     *
     * @param step the last step that was finished
     */
    public SimulatedCrash(String step) {
        super("crashed after: " + step);
    }
}
