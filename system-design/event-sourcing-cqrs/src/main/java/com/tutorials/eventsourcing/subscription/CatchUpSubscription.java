package com.tutorials.eventsourcing.subscription;

import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * A pull-based subscription to the global stream that remembers how far it got.
 *
 * <p>Each {@link #poll} reads one batch after the current position (only up to the
 * store's watermark, so it never skips an event that is still being published), hands
 * every event to the handler in order and saves a checkpoint every
 * {@code checkpointEvery} events. The same loop serves both phases a projection lives
 * through: <i>catching up</i> on history after a start or a rebuild, and following live
 * events once it reached the head.
 *
 * <p><b>Delivery is at least once.</b> If the process dies after handling events but
 * before the next checkpoint save, a restart re-reads them from the saved position: up
 * to {@code checkpointEvery - 1} events are delivered twice. The handler must therefore
 * be idempotent ({@code AccountSummaryProjection} ignores an event whose stream version
 * its row already has). Checkpointing after every event shrinks the window but costs one
 * write per event; storing the checkpoint in the same transaction as the read model
 * closes it.
 *
 * <p><b>Poison events.</b> A handler that throws stops the batch at that event; the next
 * poll retries it. After {@code maxAttempts} failures on the same position the event is
 * parked (kept in {@link #parked()}, the dead-letter list) and the subscription moves on,
 * so one bad event cannot stop the read model for everyone. A handler that tracks
 * positions itself has to be told, or it would take the parked event for a gap: that is
 * what {@code onParked} is for. Attempts are counted without a delay between them, so an
 * outage must not look like a bad event: a handler reports it with
 * {@link HandlerUnavailableException}, which is retried for as long as it takes.
 *
 * <p>Not thread-safe: one thread polls one subscription.
 *
 * @author Animesh Kumar Dubey
 */
public final class CatchUpSubscription {

    private final String name;
    private final EventStore store;
    private final CheckpointStore checkpoints;
    private final Consumer<StoredEvent> handler;
    private final Consumer<StoredEvent> onParked;
    private final int checkpointEvery;
    private final int maxAttempts;
    private long position;
    private int sinceCheckpoint;
    private long failingPosition;
    private int failures;
    private long delivered;
    private final List<StoredEvent> parked = new CopyOnWriteArrayList<>(); // read by the metrics thread

    /**
     * Starts (or restarts) a subscription from its saved checkpoint.
     *
     * @param name            the checkpoint name, for example {@code account-summary-v1}
     * @param store           the event store
     * @param checkpoints     where checkpoints are kept
     * @param handler         called once per event, in global order (at least once)
     * @param checkpointEvery save the position after this many handled events (at least 1)
     * @param maxAttempts     failures on one event before it is parked (at least 1)
     */
    public CatchUpSubscription(String name, EventStore store, CheckpointStore checkpoints,
                               Consumer<StoredEvent> handler, int checkpointEvery, int maxAttempts) {
        this(name, store, checkpoints, handler, checkpointEvery, maxAttempts, e -> { });
    }

    /**
     * Starts (or restarts) a subscription whose handler wants to know about parked events.
     *
     * @param name            the checkpoint name
     * @param store           the event store
     * @param checkpoints     where checkpoints are kept
     * @param handler         called once per event, in global order (at least once)
     * @param checkpointEvery save the position after this many handled events (at least 1)
     * @param maxAttempts     failures on one event before it is parked (at least 1)
     * @param onParked        called with an event that was given up on, before the next one is
     *                        delivered, for example {@code AccountSummaryProjection::skip}
     */
    public CatchUpSubscription(String name, EventStore store, CheckpointStore checkpoints,
                               Consumer<StoredEvent> handler, int checkpointEvery, int maxAttempts,
                               Consumer<StoredEvent> onParked) {
        if (checkpointEvery < 1 || maxAttempts < 1) {
            throw new IllegalArgumentException("checkpointEvery and maxAttempts must be at least 1");
        }
        this.name = Objects.requireNonNull(name, "name");
        this.store = Objects.requireNonNull(store, "store");
        this.checkpoints = Objects.requireNonNull(checkpoints, "checkpoints");
        this.handler = Objects.requireNonNull(handler, "handler");
        this.onParked = Objects.requireNonNull(onParked, "onParked");
        this.checkpointEvery = checkpointEvery;
        this.maxAttempts = maxAttempts;
        this.position = checkpoints.load(name);
    }

    /**
     * Reads and handles at most {@code maxEvents} events.
     *
     * @param maxEvents batch size, at least 1
     * @return how many events were handled (or parked); 0 when caught up or blocked on a failing event
     */
    public int poll(int maxEvents) {
        List<StoredEvent> batch = store.readAll(position, maxEvents);
        int handled = 0;
        for (StoredEvent e : batch) {
            try {
                handler.accept(e);
                failures = 0;
            } catch (HandlerUnavailableException outage) {
                break; // not this event's fault: do not count it, try again on the next poll
            } catch (RuntimeException failure) {
                if (failingPosition != e.globalPosition()) {
                    failingPosition = e.globalPosition();
                    failures = 0;
                }
                failures++;
                if (failures < maxAttempts) {
                    break; // retry this event on the next poll
                }
                parked.add(e); // dead letter: give up on it, keep the read model moving
                onParked.accept(e);
                failures = 0;
            }
            position = e.globalPosition();
            handled++;
            delivered++;
            if (++sinceCheckpoint >= checkpointEvery) {
                checkpointNow();
            }
        }
        return handled;
    }

    /**
     * Polls until the head is reached or {@code maxBatches} batches were read.
     *
     * @param batchSize  events per batch
     * @param maxBatches safety limit
     * @return total events handled
     */
    public long catchUp(int batchSize, int maxBatches) {
        long total = 0;
        for (int i = 0; i < maxBatches; i++) {
            int n = poll(batchSize);
            total += n;
            if (n == 0) {
                break;
            }
        }
        return total;
    }

    /** Saves the current position now (for example on a clean shutdown). */
    public void checkpointNow() {
        checkpoints.save(name, position);
        sinceCheckpoint = 0;
    }

    /** @return the last position handled in memory (may be ahead of the saved checkpoint) */
    public long position() {
        return position;
    }

    /** @return events between this subscription and the store's head */
    public long lag() {
        return Math.max(0, store.headPosition() - position);
    }

    /** @return events handed to the handler (or parked) by this instance */
    public long delivered() {
        return delivered;
    }

    /** @return events given up on after {@code maxAttempts} failures */
    public List<StoredEvent> parked() {
        return List.copyOf(parked);
    }

    /** @return the checkpoint name */
    public String name() {
        return name;
    }
}
