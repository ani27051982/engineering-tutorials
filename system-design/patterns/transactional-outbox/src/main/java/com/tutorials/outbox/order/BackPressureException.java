package com.tutorials.outbox.order;

/**
 * The outbox holds more pending rows than the service allows, so new writes are refused
 * (HTTP 503 with {@code Retry-After}) until the relays drain it.
 *
 * @author Animesh Kumar Dubey
 */
public class BackPressureException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param pending pending rows when the write was refused
     */
    public BackPressureException(long pending) {
        super("outbox backlog " + pending + " rows: refusing writes until the relays catch up");
    }
}
