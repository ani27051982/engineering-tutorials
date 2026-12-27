package com.tutorials.payments.psp;

import com.tutorials.payments.reconciliation.SettlementLine;
import java.util.List;
import java.util.Optional;

/**
 * The payment service provider (PSP) as our code sees it: Stripe, Adyen, Braintree and
 * the like all offer these operations in some form.
 *
 * @author Animesh Kumar Dubey
 */
public interface PaymentProvider {

    /**
     * Charges a card. A repeated idempotency key returns the original charge.
     *
     * @param request what to charge
     * @return the charge (succeeded or declined)
     * @throws ProviderTimeoutException     if no answer came in time (outcome unknown)
     * @throws ProviderUnavailableException if the provider refused before processing
     */
    ProviderCharge charge(ChargeRequest request);

    /**
     * Looks a charge up by our idempotency key: how an unknown outcome is resolved.
     *
     * <p>An empty answer says only "not so far". It is final only at a provider that closes
     * the key when it answers (as {@code RoutedPsp.statusOf} does); at any other, a copy of
     * the request still under way can charge the card later.
     *
     * @param idempotencyKey our key
     * @return the charge, or empty if the provider has not processed that key
     */
    Optional<ProviderCharge> lookup(String idempotencyKey);

    /**
     * Refunds part or all of a charge.
     *
     * @param idempotencyKey our key for this refund
     * @param chargeId       the charge
     * @param amountMinor    amount to refund
     * @return the refund
     */
    ProviderRefund refund(String idempotencyKey, String chargeId, long amountMinor);

    /** @return the provider's settlement report: every charge and refund it will pay out or claw back */
    List<SettlementLine> settlementReport();
}
