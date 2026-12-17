package com.tutorials.eventsourcing.store;

import com.tutorials.eventsourcing.domain.AccountEvent;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * An in-memory {@link EventStore}: one global list (the log) plus an index per stream.
 *
 * <p>Every method is {@code synchronized}. The check of the expected version and
 * the append must be one atomic step, otherwise two writers could both pass the
 * check and both append (a lost update). A real store gets the same guarantee
 * from a unique index on {@code (stream_id, version)} or a conditional write.
 *
 * <p>Subscribers are called inside the lock, right after an append. That keeps
 * delivery in global order, which makes a projection simple, at the cost of
 * making every append wait for the subscribers. Real systems deliver
 * asynchronously instead, so the read side lags slightly behind ("eventual
 * consistency"); {@code AccountSummaryProjection} is written to cope with both.
 *
 * @author Animesh Kumar Dubey
 */
public final class InMemoryEventStore implements EventStore {

    private final Clock clock;
    private final List<StoredEvent> log = new ArrayList<>();
    private final Map<String, List<StoredEvent>> streams = new HashMap<>();
    private final List<Consumer<StoredEvent>> subscribers = new CopyOnWriteArrayList<>();
    private long subscriberFailures;

    /**
     * Creates an empty store.
     *
     * @param clock time source for {@link StoredEvent#recordedAt()}; inject a fixed
     *              or manual clock in tests for reproducible output
     */
    public InMemoryEventStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public synchronized List<StoredEvent> append(String streamId, long expectedVersion,
                                                 List<? extends AccountEvent> events) {
        Objects.requireNonNull(streamId, "streamId");
        if (events == null || events.isEmpty()) {
            throw new IllegalArgumentException("nothing to append");
        }
        for (AccountEvent e : events) {
            if (!e.accountId().equals(streamId)) {
                throw new IllegalArgumentException("event for " + e.accountId() + " in stream " + streamId);
            }
        }
        List<StoredEvent> stream = streams.computeIfAbsent(streamId, id -> new ArrayList<>());
        long current = stream.size();
        if (expectedVersion != ANY_VERSION && expectedVersion != current) {
            throw new ConcurrencyException(streamId, expectedVersion, current);
        }
        List<StoredEvent> stored = new ArrayList<>(events.size());
        var now = clock.instant();
        for (AccountEvent e : events) {
            stored.add(new StoredEvent(streamId, ++current, log.size() + stored.size() + 1L, now, e));
        }
        // Only now, with every event built, mutate: all or nothing.
        stream.addAll(stored);
        log.addAll(stored);
        for (StoredEvent e : stored) {
            for (Consumer<StoredEvent> s : subscribers) {
                try {
                    s.accept(e);
                } catch (RuntimeException failure) {
                    // The events are already committed: failing the append now
                    // would tell the caller "not written" when it was. A broken
                    // read model must not break the write side; it catches up
                    // later from readAll(position).
                    subscriberFailures++;
                }
            }
        }
        return List.copyOf(stored);
    }

    @Override
    public synchronized List<StoredEvent> readStream(String streamId, long afterVersion) {
        List<StoredEvent> stream = streams.getOrDefault(streamId, List.of());
        int from = (int) Math.min(Math.max(afterVersion, 0), stream.size());
        return List.copyOf(stream.subList(from, stream.size()));
    }

    @Override
    public synchronized List<StoredEvent> readAll(long afterPosition) {
        int from = (int) Math.min(Math.max(afterPosition, 0), log.size());
        return List.copyOf(log.subList(from, log.size()));
    }

    @Override
    public synchronized long currentVersion(String streamId) {
        return streams.getOrDefault(streamId, List.of()).size();
    }

    @Override
    public synchronized List<StoredEvent> readAll(long afterPosition, int maxCount) {
        if (maxCount < 1) {
            throw new IllegalArgumentException("maxCount must be at least 1");
        }
        int from = (int) Math.min(Math.max(afterPosition, 0), log.size());
        return List.copyOf(log.subList(from, (int) Math.min(log.size(), (long) from + maxCount)));
    }

    @Override
    public synchronized long headPosition() {
        return log.size();
    }

    @Override
    public void subscribe(Consumer<StoredEvent> listener) {
        subscribers.add(Objects.requireNonNull(listener, "listener"));
    }

    @Override
    public void unsubscribe(Consumer<StoredEvent> listener) {
        subscribers.remove(listener);
    }

    /** @return how many times a subscriber threw while being notified */
    public synchronized long subscriberFailures() {
        return subscriberFailures;
    }

    /** @return total number of events in the store (the last global position) */
    public synchronized long size() {
        return log.size();
    }
}
