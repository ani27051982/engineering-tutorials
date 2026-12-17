package microservices.outbox;

/**
 * Moves events from the outbox to the publisher (the "message relay" or "poller").
 *
 * <p>Each run publishes pending events oldest first and marks each one sent right after it was
 * published. On the first publish failure the run stops: later events stay pending too, so
 * consumers never see event 3 before event 2.
 *
 * <p>Delivery is <em>at least once</em>: if the process dies after {@code publish} but before
 * {@code markSent}, the next run publishes the same event again. Consumers therefore have to be
 * idempotent; see {@link IdempotentConsumer}.
 *
 * @author Animesh Kumar Dubey
 */
public final class OutboxRelay {

    private final OrderStore store;
    private final EventPublisher publisher;

    /**
     * Creates the relay.
     *
     * @param store where pending events live
     * @param publisher where they go
     */
    public OutboxRelay(OrderStore store, EventPublisher publisher) {
        this.store = store;
        this.publisher = publisher;
    }

    /**
     * Publishes pending events until done or until one fails.
     *
     * @return number of events published and marked sent in this run
     */
    public int runOnce() {
        int published = 0;
        for (OutboxEvent event : store.pendingEvents()) {
            try {
                publisher.publish(event);
            } catch (RuntimeException e) {
                break; // keep it (and everything after it) pending for the next run
            }
            store.markSent(event.eventId());
            published++;
        }
        return published;
    }
}
