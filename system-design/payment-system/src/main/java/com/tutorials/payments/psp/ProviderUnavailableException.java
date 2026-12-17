package com.tutorials.payments.psp;

/**
 * The provider answered "try again later" (HTTP 503, connection refused) <em>before</em>
 * doing anything: nothing was charged, so retrying is safe and giving up means "failed".
 *
 * @author Animesh Kumar Dubey
 */
public final class ProviderUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** @param message what was refused */
    public ProviderUnavailableException(String message) {
        super(message);
    }
}
