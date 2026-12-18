package com.tutorials.mcp.support;

import java.time.Duration;
import java.util.function.BooleanSupplier;

/**
 * Bounded waiting for asynchronous effects (notifications, stderr lines) without fixed sleeps.
 *
 * <p>Why this exists: the SDK's <b>sync</b> client runs every notification consumer (progress,
 * logging, list changes) on its own {@code boundedElastic} worker. Two consequences that surprise
 * people: notifications can be observed <b>out of order</b>, and some can still be in flight when
 * {@code callTool(...)} has already returned. Code that needs "all progress for this call" must wait
 * for it and must order by the progress value, not by arrival.
 *
 * @author Animesh Kumar Dubey
 */
public final class Await {

    private Await() {
    }

    /**
     * Polls until the condition holds or the timeout elapses.
     *
     * @param condition what to wait for
     * @param timeout   upper bound
     * @return whether the condition became true
     */
    public static boolean until(BooleanSupplier condition, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }
}
