package com.tutorials.payments.psp;

/**
 * No answer within the client's timeout. The dangerous case: the provider may or may not
 * have charged the card, so the payment's outcome is <em>unknown</em> until we ask again
 * (with the same idempotency key) or a webhook tells us.
 *
 * @author Animesh Kumar Dubey
 */
public final class ProviderTimeoutException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** @param message what timed out */
    public ProviderTimeoutException(String message) {
        super(message);
    }
}
