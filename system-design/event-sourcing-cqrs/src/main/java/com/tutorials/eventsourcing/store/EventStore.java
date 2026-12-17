package com.tutorials.eventsourcing.store;

import com.tutorials.eventsourcing.domain.AccountEvent;
import java.util.List;
import java.util.function.Consumer;

/**
 * Example 2: an append-only event store with optimistic concurrency.
 *
 * <p>The store is the system of record. It only supports appending and reading:
 * no update, no delete. Corrections are new events (a refund is a deposit, not an
 * edit of the withdrawal), which is what gives event sourcing its audit trail.
 *
 * @author Animesh Kumar Dubey
 */
public interface EventStore {

    /** Pass as {@code expectedVersion} to skip the concurrency check. Use sparingly. */
    long ANY_VERSION = -1;

    /** Expected version of a stream that must not exist yet. */
    long NO_STREAM = 0;

    /**
     * Appends events to a stream atomically: either all are stored or none.
     *
     * @param streamId        the stream (aggregate id)
     * @param expectedVersion the stream version the caller's decision was based on,
     *                        {@link #NO_STREAM} for a new stream or {@link #ANY_VERSION}
     * @param events          one or more events, in order
     * @return the stored events with their assigned versions and positions
     * @throws ConcurrencyException if the stream's version is not {@code expectedVersion}
     */
    List<StoredEvent> append(String streamId, long expectedVersion, List<? extends AccountEvent> events);

    /**
     * Reads a stream from the start.
     *
     * @param streamId the stream
     * @return all its events oldest first; empty if the stream does not exist
     */
    default List<StoredEvent> readStream(String streamId) {
        return readStream(streamId, 0);
    }

    /**
     * Reads the events of a stream after a given version (used after loading a snapshot).
     *
     * @param streamId     the stream
     * @param afterVersion only events with {@code version > afterVersion} are returned
     * @return matching events, oldest first
     */
    List<StoredEvent> readStream(String streamId, long afterVersion);

    /**
     * Reads every stream interleaved in commit order (what projections consume).
     *
     * @param afterPosition only events with {@code globalPosition > afterPosition}
     * @return matching events, oldest first
     */
    List<StoredEvent> readAll(long afterPosition);

    /**
     * Reads at most {@code maxCount} events of the global stream after a position: what a
     * catch-up subscription or a projection rebuild reads, one batch at a time.
     *
     * @param afterPosition only events with {@code globalPosition > afterPosition}
     * @param maxCount      the batch size, at least 1
     * @return matching events, oldest first
     */
    default List<StoredEvent> readAll(long afterPosition, int maxCount) {
        if (maxCount < 1) {
            throw new IllegalArgumentException("maxCount must be at least 1");
        }
        List<StoredEvent> all = readAll(afterPosition);
        return all.size() <= maxCount ? all : List.copyOf(all.subList(0, maxCount));
    }

    /**
     * The newest global position a reader can safely see: every event at or below it is
     * stored and readable. Projection lag is this minus the projection's position.
     *
     * @return the head of the global stream, 0 when empty
     */
    default long headPosition() {
        List<StoredEvent> all = readAll(0);
        return all.isEmpty() ? 0 : all.getLast().globalPosition();
    }

    /**
     * @param streamId the stream
     * @return its current version (number of events), 0 if it does not exist
     */
    long currentVersion(String streamId);

    /**
     * Registers a listener called with every event after it is stored, in global
     * order. This is how the read side hears about new events.
     *
     * @param listener called once per stored event
     */
    void subscribe(Consumer<StoredEvent> listener);

    /**
     * Stops calling a listener registered with {@link #subscribe}. Stores that cannot
     * unsubscribe ignore the call.
     *
     * @param listener the listener to remove
     */
    default void unsubscribe(Consumer<StoredEvent> listener) {
    }
}
