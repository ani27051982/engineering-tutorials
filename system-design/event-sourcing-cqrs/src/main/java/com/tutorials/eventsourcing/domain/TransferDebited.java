package com.tutorials.eventsourcing.domain;

import java.util.Objects;

/**
 * Money left this account as the first step of a transfer to {@code toAccountId}.
 *
 * <p>The transfer id travels with every event of a transfer. It is the correlation id
 * the process manager uses to match events from two different accounts, and the
 * idempotency key the account uses to ignore a repeated debit.
 *
 * @param accountId   the source account (this stream)
 * @param transferId  the transfer this debit belongs to
 * @param toAccountId the account the money is going to
 * @param amountCents a positive amount in cents
 *
 * @author Animesh Kumar Dubey
 */
public record TransferDebited(String accountId, String transferId, String toAccountId, long amountCents)
        implements AccountEvent {
    /** Validates the fields. */
    public TransferDebited {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(toAccountId, "toAccountId");
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amountCents must be positive");
        }
    }
}
