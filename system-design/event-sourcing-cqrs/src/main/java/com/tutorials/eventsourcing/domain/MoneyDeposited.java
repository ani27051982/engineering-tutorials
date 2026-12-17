package com.tutorials.eventsourcing.domain;

import java.util.Objects;

/**
 * Money was paid into the account.
 *
 * @param accountId   the account
 * @param amountCents a positive amount in cents
 *
 * @author Animesh Kumar Dubey
 */
public record MoneyDeposited(String accountId, long amountCents) implements AccountEvent {
    /** Validates the fields. An event that exists must already be valid. */
    public MoneyDeposited {
        Objects.requireNonNull(accountId, "accountId");
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amountCents must be positive");
        }
    }
}
