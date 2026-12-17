package microservices.eventsourcing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Append-only storage for event streams, with a version per stream and optimistic concurrency.
 *
 * <p>Nothing is ever updated or deleted. Every append names the version the writer read; if the
 * stream has moved on since, the append fails with {@link ConcurrencyConflictException} and writes
 * nothing, so two writers can never both act on the same stale state.
 *
 * @param <E> event type
 *
 * @author Animesh Kumar Dubey
 */
public final class EventStore<E> {

    private final Map<String, List<RecordedEvent<E>>> streams = new HashMap<>();
    private final List<RecordedEvent<E>> all = new ArrayList<>(); // global append order

    /** Creates an empty store. */
    public EventStore() {
        // no streams yet
    }

    /**
     * Current version of a stream.
     *
     * @param streamId stream id
     * @return number of events in it, 0 if it does not exist
     */
    public synchronized long version(String streamId) {
        return streams.getOrDefault(streamId, List.of()).size();
    }

    /**
     * Appends events if the stream is still at the expected version. All of them are written or
     * none: the check happens before anything is added.
     *
     * @param streamId stream id
     * @param expectedVersion the version the caller read
     * @param events events to append, at least one
     * @return the stream's new version
     * @throws IllegalArgumentException if {@code events} is empty
     * @throws ConcurrencyConflictException if the stream is not at {@code expectedVersion}
     */
    public synchronized long append(String streamId, long expectedVersion, List<? extends E> events) {
        if (events.isEmpty()) {
            throw new IllegalArgumentException("nothing to append");
        }
        long actual = version(streamId);
        if (actual != expectedVersion) {
            throw new ConcurrencyConflictException(streamId, expectedVersion, actual);
        }
        List<RecordedEvent<E>> stream = streams.computeIfAbsent(streamId, id -> new ArrayList<>());
        for (E event : events) {
            RecordedEvent<E> recorded = new RecordedEvent<>(streamId, stream.size() + 1L, all.size() + 1L, event);
            stream.add(recorded);
            all.add(recorded);
        }
        return stream.size();
    }

    /**
     * The events of one stream, oldest first.
     *
     * @param streamId stream id
     * @return a copy; empty for an unknown stream
     */
    public synchronized List<RecordedEvent<E>> readStream(String streamId) {
        return List.copyOf(streams.getOrDefault(streamId, List.of()));
    }

    /**
     * Events of every stream after a global position: what a projection or relay subscribes to.
     *
     * @param afterPosition last position already seen (0 for everything)
     * @return later events in position order
     */
    public synchronized List<RecordedEvent<E>> readAll(long afterPosition) {
        int from = (int) Math.min(Math.max(afterPosition, 0), all.size());
        return List.copyOf(all.subList(from, all.size()));
    }
}
