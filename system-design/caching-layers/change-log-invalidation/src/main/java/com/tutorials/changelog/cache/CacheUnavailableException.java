package com.tutorials.changelog.cache;

/**
 * A cache node did not answer, or answered that it is not serving yet.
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
