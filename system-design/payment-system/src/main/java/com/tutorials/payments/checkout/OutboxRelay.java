package com.tutorials.payments.checkout;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Publishes unsent outbox rows to the bus, then marks them sent (a poller; production
 * relays also tail the database's change log, as Debezium does).
 *
 * <p>Publish and mark are two steps, so a relay that dies between them publishes the row
 * again after a restart: delivery is <b>at-least-once</b>, never at-most-once. The
 * {@link #crashAfterPublish} hook makes that happen on purpose (once per message).
 *
 * @author Animesh Kumar Dubey
 */
public final class OutboxRelay {

    private final List<ServiceDatabase> databases;
    private final MessageBus bus;
    private final Set<String> crashed = new HashSet<>();
    private Predicate<Message> crashAfterPublish = m -> false;
    private long published;
    private long republished;
    private final Set<String> seen = new HashSet<>();

    /**
     * @param databases the outboxes to drain
     * @param bus       where to publish
     */
    public OutboxRelay(List<ServiceDatabase> databases, MessageBus bus) {
        this.databases = List.copyOf(databases);
        this.bus = bus;
    }

    /**
     * Makes the relay "crash" right after publishing the matching messages, before marking
     * them sent, once per message: the next pass publishes them again.
     *
     * @param which messages to crash on
     * @return this
     */
    public synchronized OutboxRelay crashAfterPublish(Predicate<Message> which) {
        this.crashAfterPublish = which;
        return this;
    }

    /**
     * One pass over every outbox.
     *
     * @return messages published in this pass
     */
    public synchronized int relayOnce() {
        int n = 0;
        for (ServiceDatabase db : databases) {
            for (Message m : db.unsent()) {
                bus.publish(m);
                n++;
                published++;
                if (!seen.add(m.id())) {
                    republished++;
                }
                if (crashAfterPublish.test(m) && crashed.add(m.id())) {
                    return n; // died before markSent: this row goes out again on the next pass
                }
                db.markSent(m.id());
            }
        }
        return n;
    }

    /** @return publishes, redeliveries included */
    public synchronized long published() {
        return published;
    }

    /** @return publishes of a row that had been published before */
    public synchronized long republished() {
        return republished;
    }

    /** @return rows waiting in every outbox */
    public int backlog() {
        return databases.stream().mapToInt(ServiceDatabase::pending).sum();
    }
}
