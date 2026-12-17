package com.tutorials.eventsourcing.projection;

import com.tutorials.eventsourcing.store.StoredEvent;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * The read model that queries are served from, behind a pointer that can be switched.
 *
 * <p>This is the blue-green deployment of a read model: queries and live events go to
 * the current projection while {@link ProjectionRebuild} replays history into a new one;
 * once the new one has caught up, {@link #switchTo} moves both queries and live events to
 * it in one step. Readers never see a half-built read model, and nothing stops while the
 * rebuild runs (a projection bug fix or a new column on a billion events can take hours).
 *
 * @author Animesh Kumar Dubey
 */
public final class SwitchableReadModel implements AccountQueries, Consumer<StoredEvent> {

    private final AtomicReference<AccountSummaryProjection> current;
    private volatile int generation = 1;

    /**
     * @param initial the projection to serve first
     */
    public SwitchableReadModel(AccountSummaryProjection initial) {
        this.current = new AtomicReference<>(Objects.requireNonNull(initial, "initial"));
    }

    /**
     * Routes a live event to the current projection. After a switch the new projection
     * may be behind or ahead of the delivering subscription; its gap and duplicate checks
     * absorb either.
     *
     * @param event the event
     */
    @Override
    public void accept(StoredEvent event) {
        current.get().accept(event);
    }

    /**
     * Serves queries and live events from {@code next} from now on.
     *
     * @param next the rebuilt projection
     * @return the projection it replaces
     */
    public AccountSummaryProjection switchTo(AccountSummaryProjection next) {
        AccountSummaryProjection old = current.getAndSet(Objects.requireNonNull(next, "next"));
        generation++;
        return old;
    }

    /** @return the projection serving queries now */
    public AccountSummaryProjection current() {
        return current.get();
    }

    /** @return 1 for the first read model, plus one per switch */
    public int generation() {
        return generation;
    }

    @Override
    public Optional<AccountSummary> find(String accountId) {
        return current.get().find(accountId);
    }

    @Override
    public List<AccountSummary> all() {
        return current.get().all();
    }

    @Override
    public long lastPosition() {
        return current.get().lastPosition();
    }

    @Override
    public boolean awaitPosition(long position, Duration timeout) throws InterruptedException {
        return current.get().awaitPosition(position, timeout);
    }
}
