package com.tutorials.ridesharing.outbox;

/**
 * Delivers outbox rows to the payment service, at least once.
 *
 * <p>The relay (a poller here; change-data-capture from the database log such as Debezium in
 * many production systems) reads unsent rows, calls the payment service with the row's
 * idempotency key, and only then marks the row as sent. A crash between the call and the
 * mark means the row is sent again after the restart: delivery is <em>at least once</em>.
 * The idempotency key turns that into <em>exactly one charge</em>, because the payment
 * service answers a repeated key with the first charge.
 *
 * @author Animesh Kumar Dubey
 */
public final class OutboxRelay {

    private final TripDatabase db;
    private final PaymentGateway payments;
    private boolean crashAfterNextCharge;

    /**
     * @param db       the store holding the outbox
     * @param payments the payment service
     */
    public OutboxRelay(TripDatabase db, PaymentGateway payments) {
        this.db = db;
        this.payments = payments;
    }

    /** Failure injection: the next run dies after the payment call and before marking the row sent. */
    public void crashAfterNextCharge() {
        crashAfterNextCharge = true;
    }

    /**
     * Sends every unsent row once.
     *
     * @return rows marked sent
     */
    public int relayOnce() {
        int sent = 0;
        for (TripDatabase.OutboxRow row : db.unsent()) {
            payments.charge(row.idempotencyKey(), row.tripId(), row.amountCents());
            if (crashAfterNextCharge) {
                crashAfterNextCharge = false;
                throw new SimulatedCrash("after the charge, before marking the outbox row sent");
            }
            db.markSent(row.id());
            sent++;
        }
        return sent;
    }
}
