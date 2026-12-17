package com.tutorials.payments.idempotency;

/**
 * The same idempotency key arrived with a different request body. Almost always a client
 * bug (a key reused for a new purchase); answering with the old result would hide it, and
 * running the new request would break the promise that a key means one operation.
 *
 * @author Animesh Kumar Dubey
 */
public final class IdempotencyKeyReusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** @param key the reused key */
    public IdempotencyKeyReusedException(String key) {
        super("idempotency key " + key + " was already used with a different request");
    }
}
