package com.tutorials.saga.core;

/**
 * How a saga is coordinated.
 *
 * @author Animesh Kumar Dubey
 */
public enum Mode {
    /** A central orchestrator sends commands and waits for replies. */
    ORCHESTRATION,
    /** Each participant reacts to the previous participant's event. */
    CHOREOGRAPHY;

    /**
     * @param text {@code orchestration} or {@code choreography}, any case
     * @return the mode
     */
    public static Mode parse(String text) {
        return valueOf(text.trim().toUpperCase(java.util.Locale.ROOT));
    }
}
