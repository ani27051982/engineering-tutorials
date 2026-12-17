package com.tutorials.payments.checkout;

/**
 * States of an order in the checkout saga.
 *
 * @author Animesh Kumar Dubey
 */
public enum OrderStatus {
    /** Stock reserved, payment requested. */
    PAYMENT_PENDING,
    /** The risk check asked for a review: nothing charged yet. */
    IN_REVIEW,
    /** Paid; the confirmation was sent. */
    CONFIRMED,
    /** Payment failed, declined or the order expired; the stock was released. */
    CANCELLED,
    /** Cancelled after the card had been charged: the charge was refunded (compensation). */
    CANCELLED_REFUNDED,
    /** Refused at once: no stock. */
    REJECTED
}
