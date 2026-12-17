package com.tutorials.payments.reconciliation;

/**
 * One line of the provider's settlement report.
 *
 * @param externalId  provider id of the charge or refund
 * @param reference   our id (payment id) as the provider stored it
 * @param type        charge or refund
 * @param grossMinor  amount charged or refunded
 * @param feeMinor    provider fee withheld
 * @param currency    currency
 *
 * @author Animesh Kumar Dubey
 */
public record SettlementLine(String externalId, String reference, Type type, long grossMinor, long feeMinor,
                             String currency) {

    /** Kind of money movement. */
    public enum Type {
        /** Money in. */
        CHARGE,
        /** Money back out. */
        REFUND
    }
}
