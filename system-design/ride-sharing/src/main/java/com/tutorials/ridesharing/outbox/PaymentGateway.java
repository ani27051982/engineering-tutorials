package com.tutorials.ridesharing.outbox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A payment provider (Stripe, Adyen, Braintree) reduced to the part that matters here: a
 * charge call that may be retried.
 *
 * <p>Real providers accept an <b>idempotency key</b> with each request and, for the same key,
 * return the first result instead of charging again (Stripe keeps keys for at least 24 hours).
 * {@code honorKeys = false} models a provider or an integration that ignores the key, to show
 * the double charge a retry then causes.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentGateway {

    /**
     * One money movement.
     *
     * @param chargeId       the provider's id
     * @param idempotencyKey the caller's key
     * @param tripId         the trip charged
     * @param amountCents    how much
     */
    public record Charge(String chargeId, String idempotencyKey, String tripId, long amountCents) {
    }

    private final boolean honorKeys;
    private final List<Charge> charges = new ArrayList<>();
    private final Map<String, Charge> byKey = new HashMap<>();
    private long requests;

    /**
     * @param honorKeys true if a repeated idempotency key returns the first charge
     */
    public PaymentGateway(boolean honorKeys) {
        this.honorKeys = honorKeys;
    }

    /**
     * Charges the rider.
     *
     * @param idempotencyKey the caller's key, the same on every retry
     * @param tripId         the trip
     * @param amountCents    how much
     * @return the charge (the earlier one for a repeated key)
     */
    public synchronized Charge charge(String idempotencyKey, String tripId, long amountCents) {
        requests++;
        if (honorKeys && byKey.containsKey(idempotencyKey)) {
            return byKey.get(idempotencyKey);
        }
        Charge c = new Charge("ch-" + (charges.size() + 1), idempotencyKey, tripId, amountCents);
        charges.add(c);
        byKey.putIfAbsent(idempotencyKey, c);
        return c;
    }

    /** @return every money movement, in order */
    public synchronized List<Charge> charges() {
        return List.copyOf(charges);
    }

    /**
     * @param tripId a trip
     * @return how many times it was charged
     */
    public synchronized long chargesFor(String tripId) {
        return charges.stream().filter(c -> c.tripId().equals(tripId)).count();
    }

    /** @return charge requests received, retries included */
    public synchronized long requests() {
        return requests;
    }
}
