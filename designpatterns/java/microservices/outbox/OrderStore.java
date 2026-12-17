package microservices.outbox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * An in-memory "database" with two tables, {@code orders} and {@code outbox}, and an all-or-nothing
 * write that stands in for a real database transaction.
 *
 * <p>The point of the Transactional Outbox pattern: the order row and the event describing it are
 * committed together. Either both exist or neither does, so there is never an order without its
 * event (lost update downstream) or an event without its order (phantom event).
 *
 * <p>The failure hooks ({@link #failNextOrderWrite()}, {@link #failNextOutboxWrite()}) let tests
 * break the write half-way and prove that the rollback leaves both tables untouched.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrderStore {

    private final Map<String, OrderRecord> orders = new LinkedHashMap<>();
    private final List<OutboxEvent> outbox = new ArrayList<>();
    private final Set<String> sentEventIds = new LinkedHashSet<>();
    private long nextEventId = 1;
    private boolean failOrderWrite;
    private boolean failOutboxWrite;

    /** Creates an empty store. */
    public OrderStore() {
        // empty tables
    }

    /** Makes the next {@link #saveOrder} fail while writing the order row. */
    public synchronized void failNextOrderWrite() {
        failOrderWrite = true;
    }

    /** Makes the next {@link #saveOrder} fail after the order row, while appending the event. */
    public synchronized void failNextOutboxWrite() {
        failOutboxWrite = true;
    }

    /**
     * Saves an order and its {@code order.created} event in one transaction.
     *
     * @param order the order
     * @return the event that was appended to the outbox
     * @throws StoreWriteException if either write fails; then neither is kept
     * @throws IllegalArgumentException if an order with the same id exists
     */
    public synchronized OutboxEvent saveOrder(OrderRecord order) {
        if (orders.containsKey(order.orderId())) {
            throw new IllegalArgumentException("duplicate order " + order.orderId());
        }
        // "BEGIN": remember enough to roll back.
        int outboxSizeBefore = outbox.size();
        long nextIdBefore = nextEventId;
        try {
            if (failOrderWrite) {
                failOrderWrite = false;
                throw new StoreWriteException("order write failed");
            }
            orders.put(order.orderId(), order);

            OutboxEvent event = new OutboxEvent("evt-" + nextEventId++, order.orderId(), "order.created",
                    order.customerId() + ":" + order.totalCents());
            if (failOutboxWrite) {
                failOutboxWrite = false;
                throw new StoreWriteException("outbox write failed");
            }
            outbox.add(event);
            return event; // "COMMIT"
        } catch (RuntimeException e) {
            // "ROLLBACK": undo whatever part of the write already happened.
            orders.remove(order.orderId());
            while (outbox.size() > outboxSizeBefore) {
                outbox.remove(outbox.size() - 1);
            }
            nextEventId = nextIdBefore;
            throw e;
        }
    }

    /**
     * Looks up an order.
     *
     * @param orderId order id
     * @return the order, or empty
     */
    public synchronized Optional<OrderRecord> findOrder(String orderId) {
        return Optional.ofNullable(orders.get(orderId));
    }

    /**
     * Number of saved orders.
     *
     * @return order count
     */
    public synchronized int orderCount() {
        return orders.size();
    }

    /**
     * Events not yet marked as sent, oldest first.
     *
     * @return pending events in insertion order
     */
    public synchronized List<OutboxEvent> pendingEvents() {
        return outbox.stream().filter(e -> !sentEventIds.contains(e.eventId())).toList();
    }

    /**
     * Marks an event as published so the relay skips it next time.
     *
     * @param eventId event id
     */
    public synchronized void markSent(String eventId) {
        sentEventIds.add(eventId);
    }

    /**
     * Total rows in the outbox (sent or not).
     *
     * @return outbox size
     */
    public synchronized int outboxSize() {
        return outbox.size();
    }
}
