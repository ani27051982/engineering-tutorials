package com.tutorials.changelog.support;

import java.util.ArrayList;
import java.util.List;

/**
 * Decides where a process dies. The code under test calls {@link #reached} after each of its
 * steps; the plan throws at the chosen one. Counting steps, and not naming them, lets a test
 * crash at every position there is: it tries 1, 2, 3, ... until a run ends without a crash.
 *
 * @author Animesh Kumar Dubey
 */
public final class CrashPlan {

    private final int crashAt;
    private final List<String> trace = new ArrayList<>();
    private int count;

    private CrashPlan(int crashAt) {
        this.crashAt = crashAt;
    }

    /** @return a plan that never crashes */
    public static CrashPlan none() {
        return new CrashPlan(0);
    }

    /**
     * @param n crash when the n-th step is reached, from 1
     * @return the plan
     */
    public static CrashPlan atStep(int n) {
        return new CrashPlan(n);
    }

    /**
     * Marks a step as done.
     *
     * @param step which step
     * @throws SimulatedCrash if this is the chosen position
     */
    public void reached(Enum<?> step) {
        if (crashAt == 0) {
            return;
        }
        trace.add(step.name());
        if (++count == crashAt) {
            throw new SimulatedCrash(step);
        }
    }

    /** @return the steps reached so far, oldest first (empty for {@link #none()}) */
    public List<String> trace() {
        return List.copyOf(trace);
    }
}
