package com.tutorials.architectures.modules.orders;

/**
 * How the saga runs.
 *
 * @param durableLog keep the saga log in the orders database (true in production). False shows
 *                   the bug: after a crash nothing knows which reservations to release.
 * @param crashAfter test hook: throw {@link ProcessCrash} right after this step was logged, or null
 * @author Animesh Kumar Dubey
 */
public record SagaOptions(boolean durableLog, SagaStep crashAfter) {

    /** @return the production settings */
    public static SagaOptions defaults() {
        return new SagaOptions(true, null);
    }
}
