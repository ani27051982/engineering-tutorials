package com.tutorials.outbox.order;

import com.tutorials.outbox.http.Json;
import com.tutorials.outbox.outbox.Outbox;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.store.ConflictException;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.Transaction;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.LongSupplier;

/**
 * The order service, written the outbox way: every change to an order and the event that
 * announces it are written in ONE local transaction. There is no call to the broker here
 * at all; relays publish later. So the event exists if and only if the change committed.
 *
 * <p>Consistency: the service itself is strongly consistent (a read after a write sees it,
 * and concurrent changes to one order are serialised by an optimistic version check, so a
 * lost update is impossible). Downstream services are eventually consistent: they see the
 * event after the publish lag, but they never see an event for a change that did not
 * commit, and never miss one for a change that did.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrderService {

    /** Table name. */
    public static final String ORDERS = "orders";

    private static final int MAX_RETRIES = 3;

    private final Database db;
    private final Outbox outbox;
    private final BackPressure backPressure;
    private final LongSupplier backlog;

    /**
     * Creates the service; the gate watches the pending rows of the outbox table.
     *
     * @param db           the database
     * @param outbox       the outbox in the same database
     * @param backPressure the write gate
     */
    public OrderService(Database db, Outbox outbox, BackPressure backPressure) {
        this(db, outbox, backPressure, outbox::pendingCount);
    }

    /**
     * Creates the service with another measure of the backlog. A log-tailing outbox needs one:
     * its table is always empty, so the events waiting in the log have to be counted.
     *
     * @param db           the database
     * @param outbox       the outbox in the same database
     * @param backPressure the write gate
     * @param backlog      events committed but not yet published
     */
    public OrderService(Database db, Outbox outbox, BackPressure backPressure, LongSupplier backlog) {
        if (outbox.db() != db) {
            throw new IllegalArgumentException("the outbox must live in the same database as the orders");
        }
        this.db = db;
        this.outbox = outbox;
        this.backPressure = backPressure;
        this.backlog = backlog;
    }

    /**
     * Creates an order and its {@code OrderCreated} event. Repeating an identical create is a
     * replay (idempotent); a different create with the same id is refused.
     *
     * @param orderId     order id
     * @param customerId  customer
     * @param amountCents amount, at least 1
     * @return the result
     * @throws IllegalArgumentException for bad input
     * @throws IllegalStateException    if the id exists with other details
     * @throws BackPressureException    if the outbox backlog is too large
     */
    public OrderResult create(String orderId, String customerId, long amountCents) {
        if (orderId == null || orderId.isBlank() || customerId == null || customerId.isBlank()) {
            throw new IllegalArgumentException("orderId and customerId are required");
        }
        if (amountCents < 1) {
            throw new IllegalArgumentException("amountCents must be >= 1");
        }
        Order existing = get(orderId);
        if (existing != null) {
            return replayOf(existing, customerId, amountCents);
        }
        admit();
        Transaction tx = db.begin();
        try {
            Order order = new Order(orderId, customerId, amountCents, "NEW", 1);
            tx.putIfVersion(ORDERS, orderId, order, 0);
            OutboxEvent ev = outbox.append(tx, orderId, 1, "OrderCreated", payload(order));
            tx.commit();
            return new OrderResult(order, ev, false);
        } catch (ConflictException raced) {
            // Another request created the same id between our read and our commit.
            return replayOf(get(orderId), customerId, amountCents);
        } finally {
            tx.abort();
        }
    }

    private OrderResult replayOf(Order existing, String customerId, long amountCents) {
        if (existing.customerId().equals(customerId) && existing.amountCents() == amountCents) {
            return new OrderResult(existing, null, true);
        }
        throw new IllegalStateException("order " + existing.orderId() + " already exists with other details");
    }

    /**
     * Moves an order to a new status and writes the matching event, retrying on a
     * concurrent change (re-read, re-check, re-write).
     *
     * @param orderId order id
     * @param status  PAID, SHIPPED or CANCELLED
     * @return the result
     * @throws NoSuchElementException if there is no such order
     * @throws IllegalStateException  if the transition is not allowed
     * @throws ConflictException      if it kept racing other writers
     */
    public OrderResult changeStatus(String orderId, String status) {
        ConflictException last = null;
        for (int attempt = 0; attempt < MAX_RETRIES; attempt++) {
            admit();
            Transaction tx = db.begin();
            try {
                Order current = (Order) tx.get(ORDERS, orderId);
                if (current == null) {
                    throw new NoSuchElementException("no order " + orderId);
                }
                if (!current.canMoveTo(status)) {
                    throw new IllegalStateException("cannot move order " + orderId + " from " + current.status()
                            + " to " + status);
                }
                Order next = new Order(orderId, current.customerId(), current.amountCents(), status,
                        current.version() + 1);
                tx.putIfVersion(ORDERS, orderId, next, current.version());
                OutboxEvent ev = outbox.append(tx, orderId, next.version(), eventType(status), payload(next));
                tx.commit();
                return new OrderResult(next, ev, false);
            } catch (ConflictException raced) {
                last = raced;
            } finally {
                tx.abort();
            }
        }
        throw last;
    }

    /**
     * Changes an order's amount (any number of times) and writes {@code OrderAmended}; the
     * simulation uses it to give hot orders long event histories.
     *
     * @param orderId     order id
     * @param amountCents the new amount, at least 1
     * @return the result
     * @throws NoSuchElementException if there is no such order
     * @throws ConflictException      if it kept racing other writers
     */
    public OrderResult amend(String orderId, long amountCents) {
        if (amountCents < 1) {
            throw new IllegalArgumentException("amountCents must be >= 1");
        }
        ConflictException last = null;
        for (int attempt = 0; attempt < MAX_RETRIES; attempt++) {
            admit();
            Transaction tx = db.begin();
            try {
                Order current = (Order) tx.get(ORDERS, orderId);
                if (current == null) {
                    throw new NoSuchElementException("no order " + orderId);
                }
                Order next = new Order(orderId, current.customerId(), amountCents, current.status(),
                        current.version() + 1);
                tx.putIfVersion(ORDERS, orderId, next, current.version());
                OutboxEvent ev = outbox.append(tx, orderId, next.version(), "OrderAmended", payload(next));
                tx.commit();
                return new OrderResult(next, ev, false);
            } catch (ConflictException raced) {
                last = raced;
            } finally {
                tx.abort();
            }
        }
        throw last;
    }

    /**
     * Reads an order (read-your-writes: the same database the write went to).
     *
     * @param orderId order id
     * @return the order, or null
     */
    public Order get(String orderId) {
        return (Order) db.get(ORDERS, orderId);
    }

    private void admit() {
        long pending = backlog.getAsLong();
        if (!backPressure.admit(pending)) {
            throw new BackPressureException(pending);
        }
    }

    /** @return true if a write would be refused now (counts nothing, for metrics) */
    public boolean refusingWrites() {
        return backPressure.refusing(backlog.getAsLong());
    }

    /** @return the write gate */
    public BackPressure backPressure() {
        return backPressure;
    }

    static String eventType(String status) {
        return switch (status) {
            case "PAID" -> "OrderPaid";
            case "SHIPPED" -> "OrderShipped";
            case "CANCELLED" -> "OrderCancelled";
            default -> throw new IllegalArgumentException("unknown status " + status);
        };
    }

    static String payload(Order o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orderId", o.orderId());
        m.put("customerId", o.customerId());
        m.put("amountCents", o.amountCents());
        m.put("status", o.status());
        m.put("version", o.version());
        return Json.write(m);
    }
}
