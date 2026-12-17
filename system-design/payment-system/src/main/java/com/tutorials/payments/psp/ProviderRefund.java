package com.tutorials.payments.psp;

import java.time.Instant;

/**
 * A refund as the provider recorded it.
 *
 * @param refundId    provider's id ({@code re_1}, ...)
 * @param chargeId    the charge refunded
 * @param amountMinor amount
 * @param currency    currency
 * @param createdAt   provider time
 */
public record ProviderRefund(String refundId, String chargeId, long amountMinor, String currency,
                             Instant createdAt) {
}
