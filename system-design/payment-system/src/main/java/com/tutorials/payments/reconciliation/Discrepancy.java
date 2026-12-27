package com.tutorials.payments.reconciliation;

/**
 * One difference between our ledger and the provider's report.
 *
 * @param kind           what is wrong
 * @param externalId     the provider's charge or refund id
 * @param reference      our payment id
 * @param ledgerMinor    amount in our ledger (0 if absent)
 * @param providerMinor  amount in the report (0 if absent)
 * @param note           details (currency or type mismatch)
 *
 * @author Animesh Kumar Dubey
 */
public record Discrepancy(Kind kind, String externalId, String reference, long ledgerMinor, long providerMinor,
                          String note) {

    /** The kinds of difference. */
    public enum Kind {
        /** In our ledger, not in the report, and old enough that it should be. */
        MISSING_FROM_PROVIDER,
        /** In the report, not in our ledger: money moved that we did not record. */
        UNEXPECTED_IN_REPORT,
        /** In both, but amount, currency or type differ. */
        MISMATCHED,
        /** Our ledger booked the same provider id more than once (one entry per extra row). */
        DUPLICATE_IN_LEDGER,
        /** The report lists the same provider id more than once (one entry per extra line). */
        DUPLICATE_IN_REPORT
    }
}
