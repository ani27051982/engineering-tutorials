package com.tutorials.architectures.modules.payments;

import java.util.Optional;

/**
 * The payments module's public API.
 *
 * @author Animesh Kumar Dubey
 */
public interface PaymentsApi {

    /**
     * Charges once per payment id, however often it is called.
     *
     * @param paymentId   idempotency key (the order id)
     * @param userId      the customer
     * @param amountCents amount
     * @return the result
     * @throws com.tutorials.architectures.shared.DependencyException if the provider did not answer;
     *         the payment stays {@code PENDING} and the same call can be retried safely
     */
    PaymentResult charge(String paymentId, String userId, long amountCents);

    /**
     * The compensation of {@link #charge}: refunds an approved charge, voids a pending or
     * unknown one (so a late charge is refused), leaves a declined one alone. Idempotent.
     *
     * @param paymentId the id
     * @return the status afterwards
     */
    PaymentStatus refundIfCharged(String paymentId);

    /**
     * A payment record.
     *
     * @param paymentId the id
     * @return the record, or empty
     */
    Optional<Payment> payment(String paymentId);
}
