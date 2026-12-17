package com.tutorials.payments.ledger;

import java.time.Instant;
import java.util.List;

/**
 * A posted, balanced, immutable transaction.
 *
 * @param id          sequential id ({@code tx-1}, ...)
 * @param kind        what it records: CAPTURE, REFUND, SETTLEMENT, REVERSAL, ...
 * @param reference   our business id (the payment id)
 * @param externalId  the provider's id for the same event (charge or refund id), or null
 * @param currency    the one currency of every entry
 * @param postedAt    when it was posted
 * @param entries     at least two; debits equal credits
 *
 * @author Animesh Kumar Dubey
 */
public record LedgerTransaction(String id, String kind, String reference, String externalId, String currency,
                                Instant postedAt, List<Entry> entries) {

    /**
     * @param account an account name
     * @return the net effect on that account, positive for debits
     */
    public long netDebit(String account) {
        long net = 0;
        for (Entry e : entries) {
            if (e.account().equals(account)) {
                net += e.direction() == Direction.DEBIT ? e.amountMinor() : -e.amountMinor();
            }
        }
        return net;
    }
}
