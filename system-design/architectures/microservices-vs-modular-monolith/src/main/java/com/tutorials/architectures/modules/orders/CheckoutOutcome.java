package com.tutorials.architectures.modules.orders;

/**
 * What a checkout ended with.
 *
 * @author Animesh Kumar Dubey
 */
public enum CheckoutOutcome {
    /** Paid, stock sold, order confirmed. */
    CONFIRMED,
    /** Paid; the last steps (sell the stock, confirm the order) are retried in the background. */
    PENDING,
    /** Nothing in the cart. */
    EMPTY_CART,
    /** Not enough stock; nothing was taken. */
    OUT_OF_STOCK,
    /** The card was declined; nothing was taken. */
    PAYMENT_DECLINED,
    /** A dependency failed or timed out; whatever was done has been undone (or will be). */
    FAILED;

    /** @return the HTTP status the public API answers with */
    public int httpStatus() {
        return switch (this) {
            case CONFIRMED -> 201;
            case PENDING -> 202;
            case EMPTY_CART, OUT_OF_STOCK -> 409;
            case PAYMENT_DECLINED -> 402;
            case FAILED -> 503;
        };
    }
}
