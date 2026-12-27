package com.tutorials.eventsourcing.snapshot;

import java.util.Objects;
import java.util.Set;

/**
 * The state of one account at a given version, saved so that loading it does not
 * require replaying the whole history.
 *
 * <p>A snapshot is a cache, never the source of truth: it can always be deleted and
 * rebuilt from the events. That is also why its format may change freely (throw old
 * snapshots away), while the event format may not.
 *
 * <p>It must hold <i>all</i> the state that decisions depend on, not only what a screen
 * shows: {@code transferRefs} (the transfer steps already applied) is what makes a
 * repeated transfer command a no-op. A snapshot that dropped it would make a redelivered
 * transfer pay twice after the next snapshot (see the regression test
 * {@code bugSnapshotWithoutTransferRefsLetARedeliveredCreditPayTwice}). The price: these ids
 * are never removed, so the snapshot of an account that takes part in many transfers grows
 * with every one of them. A real ledger keeps them in an index by account and transfer id,
 * or forgets ids older than the longest possible retry.
 *
 * @param accountId    the account
 * @param version      number of events the state includes
 * @param owner        owner at that version
 * @param balanceCents balance at that version
 * @param transferRefs transfer steps already applied, such as {@code debit:t1}
 *
 * @author Animesh Kumar Dubey
 */
public record Snapshot(String accountId, long version, String owner, long balanceCents, Set<String> transferRefs) {
    /** Validates the fields and copies the set. */
    public Snapshot {
        Objects.requireNonNull(accountId, "accountId");
        if (version < 0) {
            throw new IllegalArgumentException("version must not be negative");
        }
        transferRefs = transferRefs == null ? Set.of() : Set.copyOf(transferRefs);
    }

    /**
     * A snapshot of an account that has never taken part in a transfer.
     *
     * @param accountId    the account
     * @param version      number of events the state includes
     * @param owner        owner at that version
     * @param balanceCents balance at that version
     */
    public Snapshot(String accountId, long version, String owner, long balanceCents) {
        this(accountId, version, owner, balanceCents, Set.of());
    }
}
