package com.tutorials.eventsourcing.domain;

import java.util.Objects;

/**
 * The account was opened for {@code owner}. Always the first event of a stream.
 *
 * @param accountId the new account's id
 * @param owner     the account holder's name
 *
 * @author Animesh Kumar Dubey
 */
public record AccountOpened(String accountId, String owner) implements AccountEvent {
    /** Validates that both fields are present. */
    public AccountOpened {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(owner, "owner");
    }
}
