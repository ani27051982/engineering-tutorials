package com.tutorials.payments.idempotency;

/**
 * A request with this key is still running (the client retried before the first attempt
 * answered). The caller should retry later; running it twice would charge twice.
 *
 * @author Animesh Kumar Dubey
 */
public final class RequestInProgressException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** @param key the key whose first request has not finished */
    public RequestInProgressException(String key) {
        super("a request with idempotency key " + key + " is still in progress");
    }
}
