package com.tutorials.payments.payment;

/**
 * A payment was asked to move to a state its current state does not lead to.
 *
 * @author Animesh Kumar Dubey
 */
public final class IllegalPaymentTransitionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final PaymentStatus from;

    /**
     * @param paymentId the payment
     * @param from      its state
     * @param to        the requested state
     */
    public IllegalPaymentTransitionException(String paymentId, PaymentStatus from, PaymentStatus to) {
        super(paymentId + " cannot go from " + from + " to " + to);
        this.from = from;
    }

    /** @return the payment's state when the move was refused */
    public PaymentStatus from() {
        return from;
    }
}
