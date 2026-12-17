package com.tutorials.payments.risk;

/**
 * What the risk service scores.
 *
 * @param paymentId   our payment id
 * @param merchantId  the merchant
 * @param amountMinor amount
 * @param currency    ISO code
 * @param cardToken   the card token
 *
 * @author Animesh Kumar Dubey
 */
public record RiskRequest(String paymentId, String merchantId, long amountMinor, String currency, String cardToken) {
}
