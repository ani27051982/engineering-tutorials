package com.tutorials.controlplane.support;

import java.util.ArrayList;
import java.util.List;

/**
 * Ends the program after its n-th step and remembers the names of the steps.
 *
 * @author Animesh Kumar Dubey
 */
public final class CrashPlan implements StepHook {

    private final int crashAt;
    private final List<String> trace = new ArrayList<>();

    /**
     * Creates a plan.
     *
     * @param crashAt number of the step to die after, counted from 1; 0 for never
     */
    public CrashPlan(int crashAt) {
        this.crashAt = crashAt;
    }

    @Override
    public void after(String step) {
        trace.add(step);
        if (trace.size() == crashAt) {
            throw new SimulatedCrash(step);
        }
    }

    /** @return the steps so far, in order */
    public List<String> trace() {
        return List.copyOf(trace);
    }
}
