package com.tutorials.parking.events;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Observer pattern: the garage publishes occupancy events and does not know who listens
 * (display boards, the search feed, metrics). In production this is the outbox of the site
 * database feeding a log such as Kafka; here it is an in-process list of subscribers called
 * synchronously, in sequence order.
 *
 * @author Animesh Kumar Dubey
 */
public final class EventBus {

    private final List<Consumer<OccupancyEvent>> subscribers = new CopyOnWriteArrayList<>();

    /**
     * Adds a subscriber.
     *
     * @param s called for every event
     */
    public void subscribe(Consumer<OccupancyEvent> s) {
        subscribers.add(s);
    }

    /**
     * Delivers an event to every subscriber.
     *
     * @param e event
     */
    public void publish(OccupancyEvent e) {
        for (Consumer<OccupancyEvent> s : subscribers) {
            s.accept(e);
        }
    }
}
