package com.tutorials.writepolicies.db;

/**
 * The database refused or did not answer: an injected failure, a timeout while it is down.
 * {@link #micros()} is how long the caller waited before it found out.
 *
 * @author Animesh Kumar Dubey
 */
public final class DbException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final long micros;

    /**
     * Creates the exception.
     *
     * @param message what failed
     * @param micros  time spent before the failure was seen
     */
    public DbException(String message, long micros) {
        super(message);
        this.micros = micros;
    }

    /** @return time spent before the failure was seen, in microseconds */
    public long micros() {
        return micros;
    }
}
