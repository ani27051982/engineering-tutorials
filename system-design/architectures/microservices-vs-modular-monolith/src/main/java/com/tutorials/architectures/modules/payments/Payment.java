package com.tutorials.architectures.modules.payments;

/**
 * A payment record (table {@code payments.payments}).
 *
 * @param id            payment id (the order id): the idempotency key
 * @param userId        the customer
 * @param amountCents   amount
 * @param status        state
 * @param providerCalls how many times the provider was asked to charge
 * @param reference     the provider's reference, or null
 * @author Animesh Kumar Dubey
 */
public record Payment(String id, String userId, long amountCents, PaymentStatus status, int providerCalls,
                      String reference) {

    /**
     * Copy with another status.
     *
     * @param s the status
     * @return the copy
     */
    public Payment with(PaymentStatus s) {
        return new Payment(id, userId, amountCents, s, providerCalls, reference);
    }
}
