package com.tutorials.controlplane.support;

/**
 * Called after every step that leaves something behind (a file, an object, a pointer). The normal
 * hook does nothing. {@link CrashPlan} ends the program there, and a test can let another
 * publisher run in between, which is what a long pause looks like from the outside.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface StepHook {

    /**
     * A step is done.
     *
     * @param step its name
     */
    void after(String step);

    /** @return the hook that does nothing */
    static StepHook none() {
        return step -> { };
    }
}
