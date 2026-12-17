package com.tutorials.payments.ledger;

/**
 * A transaction was refused: it does not balance, or breaks another ledger
 * rule.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnbalancedTransactionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** @param message which rule was broken */
    public UnbalancedTransactionException(String message) {
        super(message);
    }
}
