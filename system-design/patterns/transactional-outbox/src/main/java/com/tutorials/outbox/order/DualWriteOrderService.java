package com.tutorials.outbox.order;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.broker.PublishException;
import com.tutorials.outbox.store.CrashPoint;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.SimulatedCrashException;
import com.tutorials.outbox.store.Transaction;

/**
 * The broken design this lesson replaces: write the database, then publish to the broker
 * (or the other way round) as two separate operations. There is no transaction that spans
 * a database and a broker, so a crash or error between the two writes leaves them
 * disagreeing:
 * <ul>
 *   <li>commit, then crash before publishing: the order exists, no service ever hears of it
 *       (a lost event);</li>
 *   <li>publish, then the commit fails: services act on an order that does not exist
 *       (a phantom event).</li>
 * </ul>
 * Kept only so the tests can show both anomalies next to the outbox fix.
 *
 * @author Animesh Kumar Dubey
 */
public final class DualWriteOrderService {

    private final Database db;
    private final MessageBroker broker;
    private boolean crashBetweenWrites;

    /**
     * Creates the service.
     *
     * @param db     the database
     * @param broker the broker it publishes to directly
     */
    public DualWriteOrderService(Database db, MessageBroker broker) {
        this.db = db;
        this.broker = broker;
    }

    /** Arms a process crash between the two writes of the next call. */
    public void crashBetweenWrites() {
        this.crashBetweenWrites = true;
    }

    /**
     * Commit the order, then publish. A crash in between loses the event.
     *
     * @param orderId     order id
     * @param customerId  customer
     * @param amountCents amount
     * @return the order
     * @throws PublishException if the publish fails (the order stays committed)
     */
    public Order createCommitThenPublish(String orderId, String customerId, long amountCents) throws PublishException {
        Order order = new Order(orderId, customerId, amountCents, "NEW", 1);
        Transaction tx = db.begin();
        tx.putIfVersion(OrderService.ORDERS, orderId, order, 0);
        tx.commit();
        if (crashBetweenWrites) {
            crashBetweenWrites = false;
            throw new SimulatedCrashException("after the order committed, before the publish");
        }
        broker.publish(Message.of("dual-" + orderId, orderId, 1, "OrderCreated", OrderService.payload(order),
                db.clock().millis(), "order-service"));
        return order;
    }

    /**
     * Publish, then commit the order. A failed commit leaves a phantom event.
     *
     * @param orderId     order id
     * @param customerId  customer
     * @param amountCents amount
     * @return the order
     * @throws PublishException if the publish fails (nothing is written)
     */
    public Order createPublishThenCommit(String orderId, String customerId, long amountCents) throws PublishException {
        Order order = new Order(orderId, customerId, amountCents, "NEW", 1);
        broker.publish(Message.of("dual-" + orderId, orderId, 1, "OrderCreated", OrderService.payload(order),
                db.clock().millis(), "order-service"));
        if (crashBetweenWrites) {
            crashBetweenWrites = false;
            db.crashOnNextCommit(CrashPoint.AFTER_CHANGES_BEFORE_COMMIT_RECORD);
        }
        Transaction tx = db.begin();
        tx.putIfVersion(OrderService.ORDERS, orderId, order, 0);
        tx.commit();
        return order;
    }
}
