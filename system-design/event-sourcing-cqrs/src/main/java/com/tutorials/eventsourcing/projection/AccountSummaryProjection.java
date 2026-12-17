package com.tutorials.eventsourcing.projection;

import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.domain.MoneyWithdrawn;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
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
 * catch-up read from the store before the new event is applied.
 *
 * @author Animesh Kumar Dubey
 */
public final class AccountSummaryProjection implements Consumer<StoredEvent> {

    private final EventStore store;
    private final Map<String, AccountSummary> rows = new ConcurrentHashMap<>();
    private long lastPosition;
    private long totalDepositedCents;
    private long totalWithdrawnCents;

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
    public synchronized void accept(StoredEvent stored) {
        if (stored.globalPosition() <= lastPosition) {
            return; // duplicate delivery: already applied
        }
        if (stored.globalPosition() > lastPosition + 1) {
            catchUp(); // we missed something; read it in order first
            if (stored.globalPosition() <= lastPosition) {
                return;
            }
        }
        applyInOrder(stored);
    }

    /** Applies every stored event after {@link #lastPosition()}. */
    public synchronized void catchUp() {
        for (StoredEvent e : store.readAll(lastPosition)) {
            applyInOrder(e);
        }
    }

    /** Example 3 on the read side: throw the read model away and replay everything. */
    public synchronized void rebuild() {
        rows.clear();
        lastPosition = 0;
        totalDepositedCents = 0;
        totalWithdrawnCents = 0;
        catchUp();
    }

    private void applyInOrder(StoredEvent stored) {
        String id = stored.streamId();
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
        }
        lastPosition = stored.globalPosition();
    }

    private static AccountSummary transaction(AccountSummary row, long deltaCents, StoredEvent stored) {
        return new AccountSummary(row.accountId(), row.owner(), row.balanceCents() + deltaCents,
                row.transactionCount() + 1, stored.version(), stored.recordedAt());
    }

    // ---- queries: no business rules, no event store access, just reads ----

    /**
     * @param accountId the account
     * @return its summary, if the projection has seen it opened
     */
    public Optional<AccountSummary> find(String accountId) {
        return Optional.ofNullable(rows.get(accountId));
    }

    /** @return every summary, sorted by account id */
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

    /** @return the global position of the last applied event */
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
