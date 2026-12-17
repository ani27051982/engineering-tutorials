package microservices.outbox;

import java.util.ArrayList;
import java.util.List;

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

    /**
     * Runnable demo of the Outbox lesson: the order row and its {@code order.created} event are
     * written in one local transaction (a failed write leaves neither), a relay publishes pending
     * events afterwards, a failed publish keeps the event for the next run, and a lost
     * acknowledgement causes a second delivery that the idempotent consumer skips.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.outbox.OutboxRelay}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Outbox: OrderStore + OutboxRelay ==");
        OrderStore store = new OrderStore();
        List<String> invoices = new ArrayList<>();
        IdempotentConsumer billing = new IdempotentConsumer(e -> invoices.add("invoice for " + e.aggregateId()));
        // mode[0]: 0 = broker works, 1 = broker down, 2 = delivered but the ack is lost
        int[] mode = {0};
        OutboxRelay relay = new OutboxRelay(store, event -> {
            if (mode[0] == 1) {
                throw new IllegalStateException("broker unavailable");
            }
            billing.accept(event);
            if (mode[0] == 2) {
                throw new IllegalStateException("ack timed out");
            }
        });
        OutboxEvent event = store.saveOrder(new OrderRecord("o1", "ann", 1999));
        System.out.println("saveOrder(o1) -> " + event + ", orders " + store.orderCount() + ", outbox " + store.outboxSize());
        store.failNextOutboxWrite();
        try {
            store.saveOrder(new OrderRecord("o2", "bob", 500));
        } catch (StoreWriteException e) {
            // Atomicity is the point: never an order without its event, or an event without its order.
            System.out.println("saveOrder(o2) with failing outbox write -> error: " + e.getMessage() + "; o2 stored: "
                    + store.findOrder("o2").isPresent() + ", outbox " + store.outboxSize());
        }
        mode[0] = 1;
        System.out.println("relay.runOnce() with broker down -> published " + relay.runOnce() + ", pending "
                + store.pendingEvents().size());
        mode[0] = 2;
        System.out.println("relay.runOnce(), delivered but ack lost -> published " + relay.runOnce() + ", pending "
                + store.pendingEvents().size() + ", invoices " + invoices);
        mode[0] = 0;
        System.out.println("relay.runOnce() again -> published " + relay.runOnce() + ", pending "
                + store.pendingEvents().size() + ", invoices " + invoices + ", duplicates skipped "
                + billing.duplicatesSkipped());
        System.out.println("relay.runOnce() with nothing pending -> published " + relay.runOnce());
    }
}
