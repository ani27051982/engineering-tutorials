package com.tutorials.eventsourcing.subscription;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Durable checkpoints: the last global position each named subscriber has finished.
 *
 * <p>In production this is a row in the read model's own database (ideally written in
 * the same transaction as the read model, which makes the projection exactly-once) or a
 * consumer offset in Kafka. Here it is a map that outlives the subscriptions using it, so
 * tests can "crash" a subscription and restart it from the saved position.
 *
 * @author Animesh Kumar Dubey
 */
public final class CheckpointStore {

    private final Map<String, Long> positions = new ConcurrentHashMap<>();
    private final AtomicLong saves = new AtomicLong();

    /**
     * @param name subscriber name
     * @return its saved position, 0 if it never saved one
     */
    public long load(String name) {
        return positions.getOrDefault(name, 0L);
    }

    /**
     * Saves a position. A checkpoint never moves backwards.
     *
     * @param name     subscriber name
     * @param position the last position fully handled
     */
    public void save(String name, long position) {
        positions.merge(name, position, Math::max);
        saves.incrementAndGet();
    }

    /** @return how many saves happened (each one is a write in production) */
    public long saves() {
        return saves.get();
    }
}
