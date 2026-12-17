package com.tutorials.eventsourcing.domain;

import java.util.Objects;

/**
 * Compensation: a transfer could not be completed, so the debited money was given
 * back to the source account. History is not edited: the debit stays in the stream and
 * this new fact cancels it out.
 *
 * @param accountId   the source account (this stream)
 * @param transferId  the transfer that failed
 * @param amountCents the amount given back, in cents
 *
 * @author Animesh Kumar Dubey
 */
public record TransferRefunded(String accountId, String transferId, long amountCents) implements AccountEvent {
    /** Validates the fields. */
    public TransferRefunded {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(transferId, "transferId");
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amountCents must be positive");
        }
    }
}
