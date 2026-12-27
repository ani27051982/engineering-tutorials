package com.tutorials.eventsourcing.store;

import com.tutorials.eventsourcing.domain.AccountEvent;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;

/**
 * An event store split into partitions by aggregate id, with one global ordered stream.
 *
 * <p><b>Writes scale with partitions.</b> Each partition has its own lock and its own
 * stream index, so appends to accounts in different partitions run side by side and share
 * only two short steps under the sequencer lock (reserve, publish). The expected-version
 * check only needs the lock of the stream's own partition, because a stream never spans
 * partitions ({@link PartitionMap}).
 *
 * <p><b>Readers still get one total order.</b> Every append reserves consecutive global
 * positions from a sequencer. An append is done in two steps: (1) write to its partition
 * (version checked, positions reserved) and (2) publish to the global stream. Two
 * partitions can publish out of position order: partition A reserves 41, partition B
 * reserves 42 and publishes first. A subscriber that read 42 and saved checkpoint 42
 * would never read 41. So the store only exposes positions up to the <b>watermark</b>:
 * the highest position below which every position is published ({@link #headPosition}).
 * Position 42 stays invisible until 41 is published. This is the "high water mark" of
 * Marten and of event stores on SQL sequences, where uncommitted transactions leave the
 * same holes (see {@code bugSubscriberThatReadPastTheWatermarkSkippedAnEventForever}).
 *
 * <p><b>Rebalancing</b> ({@link #rebalance}) changes the partition count. Slots that move
 * take their streams, with their whole history, to the new partition; global positions
 * do not change, so subscribers and their checkpoints are not affected.
 *
 * <p>Subscribers registered with {@link #subscribe} are called in global order as the
 * watermark advances, inside the sequencer lock, so they must be quick and must not
 * append (lock order is partition, then sequencer). Projections in production read with a {@code CatchUpSubscription}
 * instead, which pulls batches and keeps a checkpoint.
 *
 * @author Animesh Kumar Dubey
 */
public final class PartitionedEventStore implements EventStore {

    /** One partition: the streams it owns, behind its own lock. */
    private static final class Partition {
        final Map<String, List<StoredEvent>> streams = new HashMap<>();
        long events;
    }

    /**
     * Step (1) done, step (2) pending: the events are in their partition and hold global
     * positions, but readers of the global stream cannot see them yet.
     */
    public final class PendingPublish {
        private final List<StoredEvent> events;
        private boolean published;

        private PendingPublish(List<StoredEvent> events) {
            this.events = events;
        }

        /** @return the stored events with their reserved positions */
        public List<StoredEvent> events() {
            return events;
        }

        /**
         * Makes the events part of the global stream (idempotent).
         *
         * @return the stored events
         */
        public List<StoredEvent> publish() {
            synchronized (PartitionedEventStore.this.sequencerLock) {
                if (!published) {
                    published = true;
                    publishLocked(events);
                }
            }
            return events;
        }
    }

    private final Clock clock;
    private final ReentrantReadWriteLock topology = new ReentrantReadWriteLock();
    private PartitionMap map;
    private Partition[] partitions;

    private final Object sequencerLock = new Object();
    private final List<StoredEvent> global = new ArrayList<>(); // index = position - 1; null = reserved
    private long watermark;
    private final List<Consumer<StoredEvent>> subscribers = new CopyOnWriteArrayList<>();
    private long subscriberFailures;
    private long conflicts;

    /**
     * Creates an empty store.
     *
     * @param clock      time source for {@link StoredEvent#recordedAt()}
     * @param partitions number of partitions, 1 to {@link PartitionMap#SLOTS}
     */
    public PartitionedEventStore(Clock clock, int partitions) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.map = PartitionMap.of(partitions);
        this.partitions = newPartitions(partitions);
    }

    private static Partition[] newPartitions(int n) {
        Partition[] ps = new Partition[n];
        for (int i = 0; i < n; i++) {
            ps[i] = new Partition();
        }
        return ps;
    }

    @Override
    public List<StoredEvent> append(String streamId, long expectedVersion, List<? extends AccountEvent> events) {
        return beginAppend(streamId, expectedVersion, events).publish();
    }

    /**
     * Step (1) of an append: checks the expected version in the stream's partition,
     * stores the events there and reserves their global positions. Readers of the
     * stream see them at once; readers of the global stream only after
     * {@link PendingPublish#publish()}. {@link #append} does both steps; tests and the
     * load simulation call them separately to interleave partitions.
     *
     * @param streamId        the stream
     * @param expectedVersion as in {@link EventStore#append}
     * @param events          one or more events of that stream
     * @return the pending publication
     * @throws ConcurrencyException if the stream is not at {@code expectedVersion}
     */
    public PendingPublish beginAppend(String streamId, long expectedVersion, List<? extends AccountEvent> events) {
        Objects.requireNonNull(streamId, "streamId");
        if (events == null || events.isEmpty()) {
            throw new IllegalArgumentException("nothing to append");
        }
        for (AccountEvent e : events) {
            if (!e.accountId().equals(streamId)) {
                throw new IllegalArgumentException("event for " + e.accountId() + " in stream " + streamId);
            }
        }
        topology.readLock().lock();
        try {
            Partition p = partitions[map.partitionOf(streamId)];
            synchronized (p) {
                List<StoredEvent> stream = p.streams.computeIfAbsent(streamId, id -> new ArrayList<>());
                long current = stream.size();
                if (expectedVersion != ANY_VERSION && expectedVersion != current) {
                    synchronized (sequencerLock) {
                        conflicts++;
                    }
                    throw new ConcurrencyException(streamId, expectedVersion, current);
                }
                long first;
                synchronized (sequencerLock) {
                    first = global.size() + 1L;
                    for (int i = 0; i < events.size(); i++) {
                        global.add(null);
                    }
                }
                Instant now = clock.instant();
                List<StoredEvent> stored = new ArrayList<>(events.size());
                for (AccountEvent e : events) {
                    stored.add(new StoredEvent(streamId, ++current, first + stored.size(), now, e));
                }
                stream.addAll(stored);
                p.events += stored.size();
                return new PendingPublish(List.copyOf(stored));
            }
        } finally {
            topology.readLock().unlock();
        }
    }

    private void publishLocked(List<StoredEvent> events) {
        for (StoredEvent e : events) {
            global.set((int) e.globalPosition() - 1, e);
        }
        // Advance over every contiguous published position and deliver in order.
        while (watermark < global.size() && global.get((int) watermark) != null) {
            StoredEvent next = global.get((int) watermark);
            watermark++;
            for (Consumer<StoredEvent> s : subscribers) {
                try {
                    s.accept(next);
                } catch (RuntimeException failure) {
                    subscriberFailures++; // committed already; the subscriber catches up later
                }
            }
        }
    }

    @Override
    public List<StoredEvent> readStream(String streamId, long afterVersion) {
        topology.readLock().lock();
        try {
            Partition p = partitions[map.partitionOf(streamId)];
            synchronized (p) {
                List<StoredEvent> stream = p.streams.getOrDefault(streamId, List.of());
                int from = (int) Math.min(Math.max(afterVersion, 0), stream.size());
                return List.copyOf(stream.subList(from, stream.size()));
            }
        } finally {
            topology.readLock().unlock();
        }
    }

    @Override
    public List<StoredEvent> readAll(long afterPosition) {
        return readAll(afterPosition, Integer.MAX_VALUE);
    }

    @Override
    public List<StoredEvent> readAll(long afterPosition, int maxCount) {
        if (maxCount < 1) {
            throw new IllegalArgumentException("maxCount must be at least 1");
        }
        synchronized (sequencerLock) {
            int from = (int) Math.min(Math.max(afterPosition, 0), watermark);
            int to = (int) Math.min(watermark, (long) from + maxCount);
            return List.copyOf(global.subList(from, to));
        }
    }

    /**
     * Everything published so far, holes skipped. This is the <b>wrong</b> way to read a
     * partitioned store and exists only so a test can show why: a reader that
     * checkpoints the largest position it saw skips the holes forever.
     *
     * @param afterPosition only positions above this
     * @return published events above {@code afterPosition}, including those above the watermark
     */
    public List<StoredEvent> readAllIgnoringWatermark(long afterPosition) {
        synchronized (sequencerLock) {
            List<StoredEvent> out = new ArrayList<>();
            for (int i = (int) Math.max(afterPosition, 0); i < global.size(); i++) {
                if (global.get(i) != null) {
                    out.add(global.get(i));
                }
            }
            return out;
        }
    }

    @Override
    public long headPosition() {
        synchronized (sequencerLock) {
            return watermark;
        }
    }

    /** @return the highest reserved position, published or not */
    public long reservedPosition() {
        synchronized (sequencerLock) {
            return global.size();
        }
    }

    @Override
    public long currentVersion(String streamId) {
        topology.readLock().lock();
        try {
            Partition p = partitions[map.partitionOf(streamId)];
            synchronized (p) {
                return p.streams.getOrDefault(streamId, List.of()).size();
            }
        } finally {
            topology.readLock().unlock();
        }
    }

    @Override
    public void subscribe(Consumer<StoredEvent> listener) {
        subscribers.add(Objects.requireNonNull(listener, "listener"));
    }

    @Override
    public void unsubscribe(Consumer<StoredEvent> listener) {
        subscribers.remove(listener);
    }

    /**
     * Result of a rebalance.
     *
     * @param fromPartitions partitions before
     * @param toPartitions   partitions after
     * @param slotsMoved     slots whose owner changed
     * @param streamsMoved   streams copied to another partition
     * @param eventsMoved    events copied with them
     * @param streams        streams in the store
     */
    public record Rebalance(int fromPartitions, int toPartitions, int slotsMoved, int streamsMoved, long eventsMoved,
                            int streams) {
    }

    /**
     * Changes the number of partitions, moving only the slots that must move. Appends
     * wait while it runs (a real store copies in the background and then switches each
     * slot over, like a shard migration).
     *
     * @param newPartitions the new count
     * @return what moved
     */
    public Rebalance rebalance(int newPartitions) {
        topology.writeLock().lock();
        try {
            PartitionMap next = map.rebalance(newPartitions);
            Partition[] moved = newPartitions(newPartitions);
            int streams = 0;
            int streamsMoved = 0;
            long eventsMoved = 0;
            for (int old = 0; old < partitions.length; old++) {
                for (Map.Entry<String, List<StoredEvent>> s : partitions[old].streams.entrySet()) {
                    int to = next.partitionOf(s.getKey());
                    moved[to].streams.put(s.getKey(), s.getValue());
                    moved[to].events += s.getValue().size();
                    streams++;
                    if (to != old) {
                        streamsMoved++;
                        eventsMoved += s.getValue().size();
                    }
                }
            }
            Rebalance result = new Rebalance(map.partitions(), newPartitions, map.slotsMovedTo(next), streamsMoved,
                    eventsMoved, streams);
            map = next;
            partitions = moved;
            return result;
        } finally {
            topology.writeLock().unlock();
        }
    }

    /** @return the current partition count */
    public int partitionCount() {
        topology.readLock().lock();
        try {
            return partitions.length;
        } finally {
            topology.readLock().unlock();
        }
    }

    /**
     * @param streamId a stream
     * @return the partition that owns it now
     */
    public int partitionOf(String streamId) {
        topology.readLock().lock();
        try {
            return map.partitionOf(streamId);
        } finally {
            topology.readLock().unlock();
        }
    }

    /** @return events stored per partition (the skew a hot stream causes shows here) */
    public long[] eventsPerPartition() {
        topology.readLock().lock();
        try {
            long[] out = new long[partitions.length];
            for (int i = 0; i < partitions.length; i++) {
                synchronized (partitions[i]) {
                    out[i] = partitions[i].events;
                }
            }
            return out;
        } finally {
            topology.readLock().unlock();
        }
    }

    /** @return appends rejected by the expected-version check */
    public long conflicts() {
        synchronized (sequencerLock) {
            return conflicts;
        }
    }

    /** @return how many times a subscriber threw while being notified */
    public long subscriberFailures() {
        synchronized (sequencerLock) {
            return subscriberFailures;
        }
    }
}
