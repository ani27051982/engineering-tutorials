package com.tutorials.saga.order;

import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.core.Mode;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The order service's own data: one order per saga.
 *
 * <p>The order is created {@code PENDING} by the saga's first local transaction and stays
 * there until the saga ends: that is the <b>semantic lock</b>. Anyone who reads a pending
 * order knows its outcome is not decided, and a cancel that arrives meanwhile is recorded
 * ({@code cancelRequested}) for the saga to honour before the pivot, instead of being
 * applied to data the saga is still changing.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrderService {

    /** Order states. */
    public enum Status {
        /** The saga is running (semantic lock). */
        PENDING,
        /** The saga completed. */
        APPROVED,
        /** The saga was compensated. */
        REJECTED,
        /** Cancelled at once by the naive cancel (the dirty-read bug). */
        CANCELLED
    }

    /** One order. Mutable: the service's row. */
    public static final class Order {
        private final OrderDetails details;
        private final String sagaId;
        private final Mode mode;
        private final long createdAt;
        private Status status = Status.PENDING;
        private boolean cancelRequested;
        private String reason;

        Order(OrderDetails details, String sagaId, Mode mode, long createdAt) {
            this.details = details;
            this.sagaId = sagaId;
            this.mode = mode;
            this.createdAt = createdAt;
        }

        /** @return order data */
        public OrderDetails details() {
            return details;
        }

        /** @return saga id */
        public String sagaId() {
            return sagaId;
        }

        /** @return coordination mode */
        public Mode mode() {
            return mode;
        }

        /** @return creation time (microseconds) */
        public long createdAt() {
            return createdAt;
        }

        /** @return status */
        public Status status() {
            return status;
        }

        /** @return true when a cancel arrived while the saga was running */
        public boolean cancelRequested() {
            return cancelRequested;
        }

        /** @return why it was rejected or cancelled, or null */
        public String reason() {
            return reason;
        }
    }

    private final Map<String, Order> orders = new LinkedHashMap<>();

    /**
     * Creates a PENDING order (the saga's first local transaction).
     *
     * @param details order data
     * @param sagaId  saga
     * @param mode    coordination mode
     * @param now     time
     * @return the order
     */
    public Order create(OrderDetails details, String sagaId, Mode mode, long now) {
        if (orders.containsKey(details.orderId())) {
            throw new IllegalStateException("order " + details.orderId() + " exists");
        }
        Order o = new Order(details, sagaId, mode, now);
        orders.put(details.orderId(), o);
        return o;
    }

    /**
     * @param orderId order id
     * @return the order, or null
     */
    public Order get(String orderId) {
        return orders.get(orderId);
    }

    /** @return every order */
    public Collection<Order> all() {
        return orders.values();
    }

    /**
     * Ends the semantic lock with success. Only a PENDING order changes.
     *
     * @param orderId order id
     */
    public void approve(String orderId) {
        Order o = orders.get(orderId);
        if (o != null && o.status == Status.PENDING) {
            o.status = Status.APPROVED;
        }
    }

    /**
     * Ends the semantic lock with a rollback (the compensation of "create order"). Only a
     * PENDING order changes.
     *
     * @param orderId order id
     * @param reason  why
     */
    public void reject(String orderId, String reason) {
        Order o = orders.get(orderId);
        if (o != null && o.status == Status.PENDING) {
            o.status = Status.REJECTED;
            o.reason = reason;
        }
    }

    /**
     * Records a cancel for the saga to honour (semantic lock).
     *
     * @param orderId order id
     */
    public void requestCancel(String orderId) {
        orders.get(orderId).cancelRequested = true;
    }

    /**
     * The naive cancel: flips the order at once, whatever the saga is doing (the dirty-read bug).
     *
     * @param orderId order id
     */
    public void cancelNow(String orderId) {
        Order o = orders.get(orderId);
        o.status = Status.CANCELLED;
        o.reason = "cancelled by customer";
    }
}
