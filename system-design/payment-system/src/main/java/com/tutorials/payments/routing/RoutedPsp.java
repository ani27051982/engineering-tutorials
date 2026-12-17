package com.tutorials.payments.routing;

import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderRefund;
import com.tutorials.payments.psp.ProviderUnavailableException;
import java.time.Instant;
import java.util.Optional;

/**
 * A provider as the router sees it: a name, a price, a charge call that reports its
 * latency, and a status query.
 *
 * @author Animesh Kumar Dubey
 */
public interface RoutedPsp {

    /** @return a short name such as {@code psp_a} */
    String name();

    /**
     * @param amountMinor a charge amount
     * @return what this provider charges us for it, in minor units
     */
    long feeFor(long amountMinor);

    /**
     * Sends one charge. The provider deduplicates on the request's idempotency key.
     *
     * @param request what to charge
     * @param now     when the call starts
     * @return what the caller observed
     */
    PspAttempt attempt(ChargeRequest request, Instant now);

    /**
     * Asks what happened to a key. An empty answer is authoritative: the provider never
     * processed the key, and it now refuses any late copy of that request, so the payment
     * may safely be sent to another provider.
     *
     * @param idempotencyKey our key
     * @param now            when the query is made
     * @return the charge, or empty if the key was never processed (and is now closed)
     * @throws ProviderUnavailableException if the status API itself cannot answer
     */
    Optional<ProviderCharge> statusOf(String idempotencyKey, Instant now);

    /**
     * Refunds part or all of a charge, idempotently by key.
     *
     * @param idempotencyKey our key for this refund
     * @param chargeId       the charge
     * @param amountMinor    amount
     * @param now            when
     * @return the refund
     */
    ProviderRefund refund(String idempotencyKey, String chargeId, long amountMinor, Instant now);
}
