package com.tutorials.writepolicies.cache;

/**
 * A cache node did not answer: it crashed, it is paused (a network partition, a long
 * garbage-collection pause) or a call was chosen to time out. Callers treat it as a miss on
 * reads and fall back to the database, and queue an invalidation on writes.
 *
 * @author Animesh Kumar Dubey
 */
public final class CacheUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message which node and why
     */
    public CacheUnavailableException(String message) {
        super(message);
    }
}
