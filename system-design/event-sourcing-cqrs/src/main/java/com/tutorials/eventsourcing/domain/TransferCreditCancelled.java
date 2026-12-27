package com.tutorials.eventsourcing.domain;

import java.util.Objects;

/**
 * The credit of a transfer will never be written to this account: the process manager
 * gave up on it (or the account does not exist) and may now refund the source.
 *
 * <p>This fact lives in the <b>target's</b> stream, next to where the credit would be, so
 * the expected-version check decides between the two: for one transfer the stream holds
 * either a {@link TransferCredited} or a {@code TransferCreditCancelled}, never both. A
 * refund that waits for this event can therefore not race with a credit whose answer got
 * lost or that is still on its way.
 *
 * <p>It moves no money. It can be the only event of a stream: a transfer to an account
 * that was never opened is cancelled there too, so that opening the account later cannot
 * let an old credit through.
 *
 * @param accountId  the target account (this stream)
 * @param transferId the transfer whose credit is cancelled
 * @param reason     why the manager gave up, for the audit trail
 *
 * @author Animesh Kumar Dubey
 */
public record TransferCreditCancelled(String accountId, String transferId, String reason) implements AccountEvent {
    /** Validates the fields. */
    public TransferCreditCancelled {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(reason, "reason");
    }
}
