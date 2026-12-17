package com.tutorials.payments.reconciliation;

/**
 * One line of a large reconciliation input, in a compact numeric form (a settlement file
 * of millions of lines is parsed into this, not into objects with string ids).
 *
 * @param id          the provider's numeric id ({@code ch_<id>} or {@code re_<id>})
 * @param refund      false for a charge, true for a refund
 * @param currency    index into {@link StreamingReconciler#CURRENCIES}
 * @param amountMinor amount
 * @param postedAt    our posting time in seconds of the day (ledger side; 0 on the report side)
 *
 * @author Animesh Kumar Dubey
 */
public record StreamLine(long id, boolean refund, int currency, long amountMinor, int postedAt) {

    /** @return the id as the provider writes it */
    public String externalId() {
        return (refund ? "re_" : "ch_") + id;
    }
}
