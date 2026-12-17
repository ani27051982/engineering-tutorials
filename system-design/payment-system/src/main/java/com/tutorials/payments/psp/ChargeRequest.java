package com.tutorials.payments.psp;

/**
 * What we ask the provider to charge.
 *
 * @param idempotencyKey our key for this charge (the payment id); the provider returns the
 *                       original charge for a repeated key instead of charging again
 * @param amountMinor    amount in minor units
 * @param currency       ISO 4217 code
 * @param cardToken      a token for the card (never the card number itself)
 *
 * @author Animesh Kumar Dubey
 */
public record ChargeRequest(String idempotencyKey, long amountMinor, String currency, String cardToken) {
}
