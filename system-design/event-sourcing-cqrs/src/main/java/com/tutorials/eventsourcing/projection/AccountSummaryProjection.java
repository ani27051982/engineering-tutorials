package com.tutorials.eventsourcing.projection;

import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.domain.MoneyWithdrawn;
import com.tutorials.eventsourcing.domain.TransferCreditCancelled;
import com.tutorials.eventsourcing.domain.TransferCredited;
import com.tutorials.eventsourcing.domain.TransferDebited;
import com.tutorials.eventsourcing.domain.TransferRefunded;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Example 5 (query side): turns the event log into a read model of account summaries.
 *
 * <p>In CQRS the write model (the aggregate) is shaped for enforcing rules and
 * the read model is shaped for queries. They can use different storage too: here
 * the read model is a map, in production often a SQL table, a search index or a
 * cache. Any number of projections can read the same events, and a new one can
 * be built later by replaying history ({@link #rebuild}).
 *
 * <p>Delivery may repeat events (at-least-once) or skip ahead (a subscriber that
 * missed some). The projection therefore tracks the last global position it
 * applied: events at or below it are ignored (idempotency), and a gap triggers a
 * catch-up read from the store before the new event is applied. An event that a
 * subscription gave up on is not a gap: {@link #skip} moves the position over it.
 *
 * <p><b>Lock order.</b> A store may deliver events while it holds its own lock (the
 * in-memory one does), so this class never calls the store while it holds the
 * projection's lock. Doing both would let an append and a rebuild wait for each other for
 * ever (see {@code bugRebuildAndAppendWaitedForEachOtherForever}).
 *
 * <p>A second, independent guard makes the rows themselves idempotent: every row keeps
 * the stream version it reflects, and an event whose version is not newer than the row's
 * is skipped. That is what protects the read model when the position is lost but the
 * rows are not: a projection worker that crashed after updating rows and before saving
 * its checkpoint restarts from the older checkpoint ({@link #resumeFrom}) and is handed
 * the same events again (see {@code bugWorkerCrashBetweenRowWriteAndCheckpointDoubleCounted}).
 *
 * <p>{@link #awaitPosition} lets a caller wait for its own write to show up
 * (read-your-writes) when events are delivered asynchronously.
 *
 * @author Animesh Kumar Dubey
 */
public final class AccountSummaryProjection implements Consumer<StoredEvent>, AccountQueries {

    private final EventStore store;
    private final Map<String, AccountSummary> rows = new ConcurrentHashMap<>();
    private long lastPosition;
    private long totalDepositedCents;
    private long totalWithdrawnCents;
    private long skippedDuplicates;

    /**
     * Creates an empty projection.
     *
     * @param store the event store to catch up from when a gap is detected
     */
    public AccountSummaryProjection(EventStore store) {
        this.store = store;
    }

    /**
     * Handles one delivered event (called by the store's subscription).
     *
     * @param stored the event with its global position
     */
    @Override
    public void accept(StoredEvent stored) {
        // A duplicate is ignored and the next position applied. Anything else is a gap: we
        // missed something, so read it in order from the store (which has this event too).
        if (!applyIfNext(stored)) {
            catchUp();
        }
    }

    /** Applies every event stored by now after {@link #lastPosition()}. */
    public void catchUp() {
        long head = store.headPosition();
        while (lastPosition() < head) {
            List<StoredEvent> missing = store.readAll(lastPosition());
            if (missing.isEmpty()) {
                return;
            }
            for (StoredEvent e : missing) {
                if (!applyIfNext(e)) {
                    break; // another thread started a rebuild: read again from its position
                }
            }
        }
    }

    /**
     * Example 3 on the read side: throw the read model away and replay everything. Queries
     * see half-built rows meanwhile; {@link ProjectionRebuild} avoids that.
     */
    public void rebuild() {
        synchronized (this) {
            rows.clear();
            lastPosition = 0;
            totalDepositedCents = 0;
            totalWithdrawnCents = 0;
        }
        catchUp();
    }

    /**
     * The subscription gave up on this event: go on without it. Its account's row stays
     * wrong until the bug is fixed and the read model rebuilt, every other row stays right.
     *
     * @param parked the event that will not be applied
     */
    public synchronized void skip(StoredEvent parked) {
        if (parked.globalPosition() == lastPosition + 1) {
            lastPosition = parked.globalPosition();
            notifyAll();
        }
    }

    /** Applies the event if it is the next one; false means that events before it are missing. */
    private synchronized boolean applyIfNext(StoredEvent stored) {
        if (stored.globalPosition() > lastPosition + 1) {
            return false;
        }
        if (stored.globalPosition() == lastPosition + 1) {
            applyInOrder(stored);
        }
        return true;
    }

    /**
     * The projection process restarted: it lost its in-memory position, but its rows are
     * durable (in production they live in a database). It continues from the checkpoint
     * the subscription saved, which may be behind the rows.
     *
     * @param checkpoint the saved position to continue from
     */
    public synchronized void resumeFrom(long checkpoint) {
        lastPosition = checkpoint;
    }

    private void applyInOrder(StoredEvent stored) {
        String id = stored.streamId();
        AccountSummary existing = rows.get(id);
        if (existing != null && stored.version() <= existing.version()) {
            // The row already includes this event: a redelivery after a restart.
            skippedDuplicates++;
        } else {
            switch (stored.event()) {
                case AccountOpened e -> rows.put(id,
                        new AccountSummary(id, e.owner(), 0, 0, stored.version(), stored.recordedAt()));
                case MoneyDeposited e -> {
                    totalDepositedCents += e.amountCents();
                    rows.computeIfPresent(id, (k, row) -> transaction(row, e.amountCents(), stored));
                }
                case MoneyWithdrawn e -> {
                    totalWithdrawnCents += e.amountCents();
                    rows.computeIfPresent(id, (k, row) -> transaction(row, -e.amountCents(), stored));
                }
                case TransferDebited e -> rows.computeIfPresent(id, (k, row) -> transaction(row, -e.amountCents(), stored));
                case TransferCredited e -> rows.computeIfPresent(id, (k, row) -> transaction(row, e.amountCents(), stored));
                case TransferCreditCancelled e -> rows.computeIfPresent(id, (k, row) -> new AccountSummary(id,
                        row.owner(), row.balanceCents(), row.transactionCount(), stored.version(), stored.recordedAt()));
                case TransferRefunded e -> rows.computeIfPresent(id, (k, row) -> transaction(row, e.amountCents(), stored));
            }
        }
        lastPosition = stored.globalPosition();
        notifyAll(); // wake readers waiting in awaitPosition
    }

    @Override
    public synchronized boolean awaitPosition(long position, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (lastPosition < position) {
            long leftMs = (deadline - System.nanoTime()) / 1_000_000;
            if (leftMs <= 0) {
                return false;
            }
            wait(leftMs);
        }
        return true;
    }

    /**
     * @return how far the read model is behind the store, in events
     */
    public long lag() {
        return Math.max(0, store.headPosition() - lastPosition());
    }

    /** @return events skipped because their row already had them (redeliveries) */
    public synchronized long skippedDuplicates() {
        return skippedDuplicates;
    }

    private static AccountSummary transaction(AccountSummary row, long deltaCents, StoredEvent stored) {
        return new AccountSummary(row.accountId(), row.owner(), row.balanceCents() + deltaCents,
                row.transactionCount() + 1, stored.version(), stored.recordedAt());
    }

    // ---- queries: no business rules, no event store access, just reads ----

    @Override
    public Optional<AccountSummary> find(String accountId) {
        return Optional.ofNullable(rows.get(accountId));
    }

    @Override
    public List<AccountSummary> all() {
        return rows.values().stream().sorted(Comparator.comparing(AccountSummary::accountId)).toList();
    }

    /**
     * @param n how many accounts
     * @return the {@code n} richest accounts, highest balance first (ties by id)
     */
    public List<AccountSummary> topByBalance(int n) {
        return rows.values().stream()
                .sorted(Comparator.comparingLong(AccountSummary::balanceCents).reversed()
                        .thenComparing(AccountSummary::accountId))
                .limit(n)
                .toList();
    }

    @Override
    public synchronized long lastPosition() {
        return lastPosition;
    }

    /** @return the sum of all deposits ever made, across accounts */
    public synchronized long totalDepositedCents() {
        return totalDepositedCents;
    }

    /** @return the sum of all withdrawals ever made, across accounts */
    public synchronized long totalWithdrawnCents() {
        return totalWithdrawnCents;
    }
}
