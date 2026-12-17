package com.tutorials.springboot2.catalog;

/**
 * Thrown for business-rule violations that Bean Validation cannot express (a bad ISBN checksum,
 * a duplicate ISBN). {@link ApiErrorHandler} maps it to HTTP 400 (or 409 for duplicates).
 *
 * @author Animesh Kumar Dubey
 */
public class InvalidBookException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Machine-readable reason, e.g. {@code invalid-isbn} or {@code duplicate-isbn}. */
    private final String code;

    /**
     * @param code    machine-readable reason
     * @param message human-readable explanation
     */
    public InvalidBookException(String code, String message) {
        super(message);
        this.code = code;
    }

    /** @return machine-readable reason used as the {@code error} field of the response */
    public String getCode() {
        return code;
    }
}
