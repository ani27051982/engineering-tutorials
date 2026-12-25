package com.tutorials.controlplane.data;

/**
 * A small circuit breaker for one address: after five failures in a row it lets nobody through for
 * two seconds, then one request to try. The circuit breaker lesson has the full story.
 *
 * @author Animesh Kumar Dubey
 */
final class Breaker {

    static final int FAILURES = 5;
    static final long OPEN_MS = 2_000;

    private int failures;
    private long closedUntil;

    /** Whether a request may go to this address. The one that may try after the pause starts a new pause. */
    synchronized boolean allows(long nowMs) {
        if (failures < FAILURES) {
            return true;
        }
        if (nowMs < closedUntil) {
            return false;
        }
        closedUntil = nowMs + OPEN_MS;
        return true;
    }

    synchronized void done(boolean ok, long nowMs) {
        if (ok) {
            failures = 0;
        } else if (++failures == FAILURES) {
            closedUntil = nowMs + OPEN_MS;
        }
    }

    synchronized boolean open() {
        return failures >= FAILURES;
    }
}
