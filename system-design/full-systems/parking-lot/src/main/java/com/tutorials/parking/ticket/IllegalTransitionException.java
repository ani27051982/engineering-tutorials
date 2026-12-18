package com.tutorials.parking.ticket;

/**
 * A ticket was asked to do something its state does not allow, such as exiting twice.
 *
 * @author Animesh Kumar Dubey
 */
public final class IllegalTransitionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Machine-readable reason. */
    private final String code;

    /**
     * @param code    {@code PAYMENT_REQUIRED}, {@code PAYMENT_IN_PROGRESS}, {@code ALREADY_EXITED},
     *                {@code VOIDED} or {@code NOT_ALLOWED}
     * @param message human-readable message
     */
    public IllegalTransitionException(String code, String message) {
        super(message);
        this.code = code;
    }

    /** @return machine-readable reason */
    public String code() {
        return code;
    }
}
