package com.tutorials.eventsourcing.store;

import com.tutorials.eventsourcing.domain.AccountEvent;
import java.time.Instant;
import java.util.Objects;

/**
 * An event as the store keeps it: the domain event plus the metadata the store
 * assigned when it was appended.
 *
 * @param streamId       the stream (aggregate id) the event belongs to
 * @param version        1-based position within its stream; the stream's version
 *                       after this event
 * @param globalPosition 1-based position across all streams; projections use it
 *                       to remember how far they have read
 * @param recordedAt     when the store accepted the event (from the injected clock)
 * @param event          the domain event itself
 *
 * @author Animesh Kumar Dubey
 */
public record StoredEvent(String streamId, long version, long globalPosition, Instant recordedAt, AccountEvent event) {
    /** Validates the metadata. */
    public StoredEvent {
        Objects.requireNonNull(streamId, "streamId");
        Objects.requireNonNull(recordedAt, "recordedAt");
        Objects.requireNonNull(event, "event");
        if (version < 1 || globalPosition < 1) {
            throw new IllegalArgumentException("versions and positions start at 1");
        }
    }
}
