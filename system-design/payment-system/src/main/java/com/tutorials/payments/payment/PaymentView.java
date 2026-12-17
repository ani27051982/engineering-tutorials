package com.tutorials.payments.payment;

import java.util.List;

/**
 * An immutable snapshot of a payment: what an API call returns and what the idempotency
 * store keeps, so a replay returns exactly what the first call returned.
 *
 * @param id               payment id
 * @param merchantId       merchant
 * @param amountMinor      amount
 * @param currency         currency
 * @param status           state
 * @param providerChargeId the provider's charge id, if known
 * @param failureReason    why it failed or is unknown, or null
 * @param refundedMinor    refunded so far
 * @param attempts         provider calls made
 *
 * @author Animesh Kumar Dubey
 */
public record PaymentView(String id, String merchantId, long amountMinor, String currency, PaymentStatus status,
                          String providerChargeId, String failureReason, long refundedMinor,
                          List<ChargeAttempt> attempts) {
}
