package com.tutorials.payments.payment;

import java.util.regex.Pattern;

/**
 * What a client asks for.
 *
 * @param merchantId  who is paid: up to 64 letters, digits, {@code . _ -} (no {@code /}, which
 *                    separates merchant and key in the idempotency store)
 * @param amountMinor amount in minor units (cents; yen for JPY)
 * @param currency    ISO 4217 code, three upper-case letters
 * @param cardToken   the card, tokenised by the provider's client library
 *
 * @author Animesh Kumar Dubey
 */
public record PaymentRequest(String merchantId, long amountMinor, String currency, String cardToken) {

    /** Smallest payment: below this the fixed part of the fees would exceed the amount. */
    public static final long MIN_AMOUNT = 50;

    /** Largest payment: keeps every sum far from {@code long} overflow. */
    public static final long MAX_AMOUNT = 100_000_000;

    private static final Pattern MERCHANT = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    /** Validates every field. */
    public PaymentRequest {
        if (merchantId == null || merchantId.isBlank()) {
            throw new IllegalArgumentException("merchantId is required");
        }
        if (!MERCHANT.matcher(merchantId).matches()) {
            throw new IllegalArgumentException("merchantId must be 1 to 64 letters, digits, '.', '_' or '-'");
        }
        if (amountMinor < MIN_AMOUNT || amountMinor > MAX_AMOUNT) {
            throw new IllegalArgumentException("amountMinor must be between " + MIN_AMOUNT + " and " + MAX_AMOUNT);
        }
        if (currency == null || !CURRENCY.matcher(currency).matches()) {
            throw new IllegalArgumentException("currency must be three upper-case letters");
        }
        if (cardToken == null || cardToken.isBlank()) {
            throw new IllegalArgumentException("cardToken is required");
        }
    }

    /** @return the fingerprint the idempotency store compares */
    public String fingerprint() {
        return com.tutorials.payments.idempotency.IdempotencyStore.fingerprint(merchantId, amountMinor, currency,
                cardToken);
    }
}
