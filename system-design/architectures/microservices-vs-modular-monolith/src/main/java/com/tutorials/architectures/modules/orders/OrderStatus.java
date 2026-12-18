package com.tutorials.architectures.modules.orders;

/**
 * State of an order.
 *
 * @author Animesh Kumar Dubey
 */
public enum OrderStatus {
    /** Created by a saga that has not finished: visible to readers, not yet final. */
    PENDING,
    /** Paid and stock sold. */
    CONFIRMED,
    /** Refused (out of stock or card declined) before anything was taken. */
    REJECTED,
    /** A saga that failed after some steps; every step was compensated. */
    CANCELLED
}
