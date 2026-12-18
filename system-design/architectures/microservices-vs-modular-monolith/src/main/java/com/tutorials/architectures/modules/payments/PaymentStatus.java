package com.tutorials.architectures.modules.payments;

/**
 * State of a payment in the payments module.
 *
 * @author Animesh Kumar Dubey
 */
public enum PaymentStatus {
    /** A provider call is in flight or its answer was lost: the outcome is unknown. */
    PENDING,
    /** Money taken. */
    APPROVED,
    /** The provider refused the card. */
    DECLINED,
    /** Money taken and given back (the compensation of an approved charge). */
    REFUNDED,
    /** Cancelled before any money moved; a late charge with this id is refused. */
    VOIDED
}
