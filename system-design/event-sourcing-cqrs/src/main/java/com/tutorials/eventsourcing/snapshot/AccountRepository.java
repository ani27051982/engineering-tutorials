package com.tutorials.eventsourcing.snapshot;

import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import java.util.List;
import java.util.Objects;

/**
 * Example 4: loads and saves accounts, taking a snapshot every N events.
 *
 * <p>Without snapshots, loading an account replays its whole history: fine for
 * 50 events, slow for 50,000. With a snapshot every N events, a load replays at
 * most N - 1 events after the newest snapshot (plus however many a batch
 * appended at once).
 *
 * <p>Choosing N: small N means more snapshot writes, large N means longer
 * replays. Snapshotting is only worth it for long-lived, busy streams; many
 * systems never need it.
 *
 * @author Animesh Kumar Dubey
 */
public final class AccountRepository {

    private final EventStore events;
    private final SnapshotStore snapshots;
    private final int snapshotEvery;
    private volatile int lastReplayedEvents;

    /**
     * Creates a repository.
     *
     * @param events        the event store (source of truth)
     * @param snapshots     where snapshots are kept
     * @param snapshotEvery take a snapshot each time the version crosses a multiple
     *                      of this number; {@code 0} disables snapshots
     */
    public AccountRepository(EventStore events, SnapshotStore snapshots, int snapshotEvery) {
        if (snapshotEvery < 0) {
            throw new IllegalArgumentException("snapshotEvery must not be negative");
        }
        this.events = Objects.requireNonNull(events, "events");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.snapshotEvery = snapshotEvery;
    }

    /**
     * Loads an account: newest snapshot (if any) plus the events after it.
     *
     * @param accountId the account
     * @return the current state; {@link BankAccount#isOpen()} is false if it does not exist
     */
    public BankAccount load(String accountId) {
        BankAccount account = snapshots.latest(accountId)
                .map(BankAccount::fromSnapshot)
                .orElseGet(() -> BankAccount.empty(accountId));
        List<StoredEvent> tail = events.readStream(accountId, account.version());
        tail.forEach(e -> account.apply(e.event()));
        lastReplayedEvents = tail.size();
        return account;
    }

    /**
     * Appends the events decided on {@code account}, applies them to it and
     * snapshots if a multiple of {@code snapshotEvery} was reached or passed.
     *
     * @param account   the account the events were decided on (its version is
     *                  the expected version)
     * @param newEvents events returned by one of the account's decide methods
     * @return the stored events
     * @throws com.tutorials.eventsourcing.store.ConcurrencyException if someone else
     *         wrote to the stream since {@code account} was loaded
     */
    public List<StoredEvent> save(BankAccount account, List<AccountEvent> newEvents) {
        long before = account.version();
        List<StoredEvent> stored = events.append(account.id(), before, newEvents);
        newEvents.forEach(account::apply);
        // Compare "which block of N are we in" before and after, rather than
        // testing version % N == 0: a batch of several events can jump over the
        // exact multiple. See snapshotIsTakenWhenABatchJumpsOverAMultipleOfN.
        if (snapshotEvery > 0 && account.version() / snapshotEvery > before / snapshotEvery) {
            snapshots.save(account.toSnapshot());
        }
        return stored;
    }

    /** @return how many events the most recent {@link #load} had to replay */
    public int lastReplayedEvents() {
        return lastReplayedEvents;
    }

    /** @return the snapshot interval (0 = disabled) */
    public int snapshotEvery() {
        return snapshotEvery;
    }
}
