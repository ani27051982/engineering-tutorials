package com.tutorials.controlplane.control;

/**
 * The admin side says no, with an HTTP status and a short reason that a program can read.
 *
 * @author Animesh Kumar Dubey
 */
public final class Rejected extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final String reason;

    /**
     * Creates the rejection.
     *
     * @param status HTTP status
     * @param reason one word for programs
     * @param text   a sentence for people
     */
    public Rejected(int status, String reason, String text) {
        super(text);
        this.status = status;
        this.reason = reason;
    }

    /** @return the HTTP status */
    public int status() {
        return status;
    }

    /** @return the reason, for programs */
    public String reason() {
        return reason;
    }
}
