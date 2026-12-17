package com.tutorials.payments.payment;

/**
 * The states of a payment (example 3). {@link #FAILED} and {@link #REFUNDED}
 * are final.
 *
 * @author Animesh Kumar Dubey
 */
public enum PaymentStatus {
    /** Recorded, not yet sent to the provider. */
    CREATED,
    /** Sent to the provider; waiting for an answer (retries happen here). */
    PROCESSING,
    /** The provider charged the card. */
    SUCCEEDED,
    /** Declined, or the provider never processed it. No money moved. */
    FAILED,
    /** Every attempt timed out: the card may or may not have been charged. Resolve by lookup or webhook. */
    UNKNOWN,
    /** Some of the amount was refunded. */
    PARTIALLY_REFUNDED,
    /** All of the amount was refunded. */
    REFUNDED;

    /** @return true for a state no transition leaves */
    public boolean isFinal() {
        return this == FAILED || this == REFUNDED;
    }
}
