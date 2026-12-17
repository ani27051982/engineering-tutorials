package com.tutorials.eventsourcing.snapshot;

import java.util.Objects;

/**
 * The state of one account at a given version, saved so that loading it does not
 * require replaying the whole history.
 *
 * <p>A snapshot is a cache, never the source of truth: it can always be deleted
 * and rebuilt from the events. That is also why its format may change freely
 * (throw old snapshots away), while the event format may not.
 *
 * @param accountId    the account
 * @param version      number of events the state includes
 * @param owner        owner at that version
 * @param balanceCents balance at that version
 *
 * @author Animesh Kumar Dubey
 */
public record Snapshot(String accountId, long version, String owner, long balanceCents) {
    /** Validates the fields. */
    public Snapshot {
        Objects.requireNonNull(accountId, "accountId");
        if (version < 0) {
            throw new IllegalArgumentException("version must not be negative");
        }
    }
}
