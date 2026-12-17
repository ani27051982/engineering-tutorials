package com.tutorials.payments.psp;

import java.time.Instant;

/**
 * A charge as the provider recorded it.
 *
 * @param chargeId       provider's id ({@code ch_1}, ...)
 * @param idempotencyKey our key (payment id)
 * @param status         succeeded or declined
 * @param amountMinor    amount
 * @param currency       currency
 * @param declineCode    why it was declined, or null
 * @param createdAt      provider time
 *
 * @author Animesh Kumar Dubey
 */
public record ProviderCharge(String chargeId, String idempotencyKey, ChargeStatus status, long amountMinor,
                             String currency, String declineCode, Instant createdAt) {
}
