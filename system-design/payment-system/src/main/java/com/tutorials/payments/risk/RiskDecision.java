package com.tutorials.payments.risk;

/**
 * What the risk check says about a payment.
 *
 * @author Animesh Kumar Dubey
 */
public enum RiskDecision {
    /** Charge it. */
    APPROVE,
    /** Hold it for a person (or a slower model) to look at; nothing is charged yet. */
    REVIEW,
    /** Refuse it; nothing is charged. */
    DECLINE
}
