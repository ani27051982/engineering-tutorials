package com.tutorials.outbox.broker;

/**
 * The broker did not acknowledge a publish.
 *
 * <p>{@link #retryable()} separates the two cases a relay must treat differently: a
 * broker that is down or slow (retry later with back-off, keep order, never give up) and
 * a message the broker will never take (move it to the dead letter table, or it blocks
 * its aggregate forever). A retryable failure may still have been written (the
 * acknowledgement was lost), which is why a retry can publish a duplicate.
 *
 * @author Animesh Kumar Dubey
 */
public class PublishException extends Exception {

    private static final long serialVersionUID = 1L;

    private final boolean retryable;

    /**
     * Creates the exception.
     *
     * @param code      error code, for example {@code BROKER_UNAVAILABLE}
     * @param retryable whether retrying can succeed
     */
    public PublishException(String code, boolean retryable) {
        super(code);
        this.retryable = retryable;
    }

    /** @return true if a later retry can succeed */
    public boolean retryable() {
        return retryable;
    }
}
