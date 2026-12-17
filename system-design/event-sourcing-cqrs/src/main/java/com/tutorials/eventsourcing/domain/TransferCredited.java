package com.tutorials.eventsourcing.domain;

import java.util.Objects;

/**
 * Money from a transfer arrived in this account (the second step of a transfer).
 *
 * @param accountId     the target account (this stream)
 * @param transferId    the transfer this credit belongs to
 * @param fromAccountId the account the money came from
 * @param amountCents   a positive amount in cents
 *
 * @author Animesh Kumar Dubey
 */
public record TransferCredited(String accountId, String transferId, String fromAccountId, long amountCents)
        implements AccountEvent {
    /** Validates the fields. */
    public TransferCredited {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(fromAccountId, "fromAccountId");
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amountCents must be positive");
        }
    }
}
