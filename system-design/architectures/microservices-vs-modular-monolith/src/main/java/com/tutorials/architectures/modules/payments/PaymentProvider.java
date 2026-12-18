package com.tutorials.architectures.modules.payments;

/**
 * The external payment service provider (PSP) the payments module calls: the one dependency
 * that is remote in BOTH architectures. Implementations: {@code psp.FakePaymentProvider} (real
 * process, injectable latency and outages) and the simulation's provider.
 *
 * <p>Both calls take the payment id as the idempotency key, as real PSPs do: a retried
 * charge with the same key does not charge twice.
 *
 * @author Animesh Kumar Dubey
 */
public interface PaymentProvider {

    /**
     * Charges a card.
     *
     * @param idempotencyKey the payment id
     * @param userId         the customer
     * @param amountCents    amount in minor units
     * @return approved or declined
     * @throws com.tutorials.architectures.shared.DependencyException on a timeout (the charge may
     *         or may not have happened) or when the provider is unreachable
     */
    ProviderCharge charge(String idempotencyKey, String userId, long amountCents);

    /**
     * Gives the money back if it was charged under this key, otherwise records that a charge
     * with this key must not happen any more (a void).
     *
     * @param idempotencyKey the payment id
     * @return true if money was returned
     */
    boolean refund(String idempotencyKey);
}
