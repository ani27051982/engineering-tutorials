package com.tutorials.eventsourcing.domain;

import java.util.Objects;

/**
 * Money was taken out of the account.
 *
 * @param accountId   the account
 * @param amountCents a positive amount in cents
 *
 * @author Animesh Kumar Dubey
 */
public record MoneyWithdrawn(String accountId, long amountCents) implements AccountEvent {
    /** Validates the fields. */
    public MoneyWithdrawn {
        Objects.requireNonNull(accountId, "accountId");
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amountCents must be positive");
        }
    }
}
