package com.tutorials.payments.psp;

/**
 * The provider's final answer for a charge.
 *
 * @author Animesh Kumar Dubey
 */
public enum ChargeStatus {
    /** Money was taken. */
    SUCCEEDED,
    /** The card issuer said no (insufficient funds, stolen card, ...). Retrying will not help. */
    DECLINED
}
