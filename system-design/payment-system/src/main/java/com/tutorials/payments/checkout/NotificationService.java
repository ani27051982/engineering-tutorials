package com.tutorials.payments.checkout;

import java.util.ArrayList;
import java.util.List;

/**
 * Sends the customer's emails: the saga's user-visible effect.
 *
 * <p>The outbox relay delivers at least once, so the same {@code SendNotification} can
 * arrive twice. The inbox (the message id recorded in the same transaction as the send)
 * turns that into exactly one email. The constructor flag turns the inbox off to show the
 * bug: one email per delivery.
 *
 * @author Animesh Kumar Dubey
 */
public final class NotificationService {

    /**
     * One email sent.
     *
     * @param orderId  the order
     * @param template which email
     */
    public record Email(String orderId, String template) {
    }

    private final ServiceDatabase db;
    private final boolean inbox;
    private final List<Email> sent = new ArrayList<>();

    /**
     * @param db    this service's database
     * @param bus   where {@code SendNotification} arrives
     * @param inbox false to skip the inbox check (the bug)
     */
    public NotificationService(ServiceDatabase db, MessageBus bus, boolean inbox) {
        this.db = db;
        this.inbox = inbox;
        bus.subscribe("SendNotification", this::handle);
    }

    private void handle(Message m) {
        db.transaction(tx -> {
            if (inbox && !tx.firstDelivery(m)) {
                return null;
            }
            sent.add(new Email(m.orderId(), m.stringField("template")));
            return null;
        });
    }

    /** @return every email sent, in order */
    public List<Email> sent() {
        return db.transaction(tx -> List.copyOf(sent));
    }

    /**
     * @param orderId an order
     * @return its emails, in order
     */
    public List<Email> sentFor(String orderId) {
        return sent().stream().filter(e -> e.orderId().equals(orderId)).toList();
    }
}
