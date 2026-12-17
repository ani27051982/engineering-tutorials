package com.tutorials.payments.webhook;

/**
 * A webhook was rejected; {@link #reason()} says which check failed.
 *
 * @author Animesh Kumar Dubey
 */
public final class WebhookVerificationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Which check failed. */
    public enum Reason {
        /** No signature header at all. */
        MISSING_HEADER,
        /** The header has no {@code t=} or no {@code v1=} part, or a non-numeric timestamp. */
        MALFORMED_HEADER,
        /** The timestamp is too far from our clock: a replay of an old request, or a bad clock. */
        TIMESTAMP_OUTSIDE_TOLERANCE,
        /** No v1 signature matches any of our secrets: forged or altered. */
        NO_VALID_SIGNATURE
    }

    private final Reason reason;

    /** @param reason which check failed */
    public WebhookVerificationException(Reason reason) {
        super("webhook rejected: " + reason);
        this.reason = reason;
    }

    /** @return which check failed */
    public Reason reason() {
        return reason;
    }
}
