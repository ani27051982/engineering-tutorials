package com.tutorials.eventsourcing.domain;

/**
 * A command was rejected by a business rule. Nothing was written.
 *
 * <p>The {@link Reason} lets the HTTP layer pick a status code without parsing
 * messages.
 *
 * @author Animesh Kumar Dubey
 */
public final class DomainException extends RuntimeException {

    /** Why a command was rejected. */
    public enum Reason {
        /** The account does not exist (no events in its stream). */
        NOT_FOUND,
        /** An account with this id was already opened. */
        ALREADY_EXISTS,
        /** The amount is not positive or does not fit, the owner is blank, or a transfer step is refused. */
        INVALID_ARGUMENT,
        /** A withdrawal larger than the balance. */
        INSUFFICIENT_FUNDS
    }

    private static final long serialVersionUID = 1L;

    private final Reason reason;

    /**
     * Creates the exception.
     *
     * @param reason  machine-readable reason
     * @param message human-readable explanation
     */
    public DomainException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    /** @return why the command was rejected */
    public Reason reason() {
        return reason;
    }
}
