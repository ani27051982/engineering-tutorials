package com.tutorials.architectures.modules.orders;

/**
 * What a checkout ended with.
 *
 * @author Animesh Kumar Dubey
 */
public enum CheckoutOutcome {
    /** Paid, stock sold, order confirmed. */
    CONFIRMED,
    /**
     * Not finished yet: paid and the last steps are retried in the background, or a repeat of a
     * checkout that is still running (nothing may have been charged yet, and it can still fail).
     * {@code GET /orders/{id}} gives the final answer.
     */
    PENDING,
    /** Nothing in the cart. */
    EMPTY_CART,
    /**
     * The cart is not the one this checkout read: another checkout bought it, or is buying it
     * right now. Nothing was taken, or it was refunded.
     */
    CART_CHANGED,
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
            case EMPTY_CART, CART_CHANGED, OUT_OF_STOCK -> 409;
            case PAYMENT_DECLINED -> 402;
            case FAILED -> 503;
        };
    }
}
