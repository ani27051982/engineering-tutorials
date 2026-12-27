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
 * {@link #switchTo} brings the new one level with the old and then moves both queries and
 * live events to it in one step. Readers never see a half-built read model or a position
 * that goes back, and nothing stops while the rebuild runs (a projection bug fix or a new
 * column on a billion events can take hours).
 *
 * @author Animesh Kumar Dubey
 */
public final class SwitchableReadModel implements AccountQueries, Consumer<StoredEvent> {

    private final AtomicReference<AccountSummaryProjection> current;
    private volatile AccountSummaryProjection incoming; // set only during a switch
    private volatile int generation = 1;

    /** How long a waiting reader stays with one projection before it looks for a switch. */
    private static final Duration WAIT_SLICE = Duration.ofMillis(20);

    /**
     * @param initial the projection to serve first
     */
    public SwitchableReadModel(AccountSummaryProjection initial) {
        this.current = new AtomicReference<>(Objects.requireNonNull(initial, "initial"));
    }

    /**
     * Routes a live event to the current projection, and during a switch first to the
     * incoming one. After a switch the new projection may be ahead of the delivering
     * subscription; its duplicate check absorbs that.
     *
     * @param event the event
     */
    @Override
    public void accept(StoredEvent event) {
        AccountSummaryProjection next = incoming;
        if (next != null) {
            next.accept(event);
        }
        current.get().accept(event);
    }

    /**
     * The subscription parked this event: tell the current projection not to wait for it.
     *
     * @param parked the event that will not be applied
     */
    public void skip(StoredEvent parked) {
        current.get().skip(parked);
    }

    /**
     * Serves queries and live events from {@code next} from now on. It is caught up first,
     * so that no reader who saw a position before the switch gets an older one after it:
     * once {@code incoming} is set, a live event reaches the new projection before the old
     * one, and every event delivered earlier is in the store and read by the catch-up.
     *
     * @param next the rebuilt projection
     * @return the projection it replaces
     */
    public synchronized AccountSummaryProjection switchTo(AccountSummaryProjection next) {
        incoming = Objects.requireNonNull(next, "next");
        try {
            next.catchUp();
            AccountSummaryProjection old = current.getAndSet(next);
            generation++;
            return old;
        } finally {
            incoming = null;
        }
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
        // The old projection gets no events after a switch, so never wait on one for long.
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            Duration left = Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
            Duration slice = left.compareTo(WAIT_SLICE) < 0 ? left : WAIT_SLICE;
            if (current.get().awaitPosition(position, slice)) {
                return true;
            }
            if (left.compareTo(WAIT_SLICE) <= 0) {
                return false;
            }
        }
    }
}
