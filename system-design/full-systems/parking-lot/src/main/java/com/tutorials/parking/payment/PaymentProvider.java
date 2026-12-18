package com.tutorials.parking.payment;

/**
 * A card acquirer or wallet, as the parking system sees it. Like real providers (Stripe's
 * {@code Idempotency-Key}, Adyen's {@code idempotencyKey}) it remembers the key of every charge
 * and answers a repeated key with the original result instead of charging again.
 *
 * @author Animesh Kumar Dubey
 */
public interface PaymentProvider {

    /**
     * Charges once per key.
     *
     * @param providerKey idempotency key sent to the provider
     * @param intent      what the charge is for (ticket and payment number); used by the fake
     *                    to detect double charges, a real provider only sees it as metadata
     * @param amountMinor amount
     * @return the result (possibly a replay of an earlier call with the same key)
     * @throws ProviderTimeoutException     no answer in time: the charge may or may not have
     *                                      happened
     * @throws ProviderUnavailableException refused before doing anything (down, overloaded)
     */
    ProviderResult charge(String providerKey, String intent, long amountMinor)
            throws ProviderTimeoutException, ProviderUnavailableException;

    /**
     * The result of a charge.
     *
     * @param chargeId    provider's id
     * @param amountMinor amount charged
     * @param declined    the card was declined (nothing charged)
     * @param replayed    this key was seen before; this is the stored result
     */
    record ProviderResult(String chargeId, long amountMinor, boolean declined, boolean replayed) {
    }

    /** No answer within the timeout. */
    final class ProviderTimeoutException extends Exception {
        private static final long serialVersionUID = 1L;

        /** Creates it. */
        public ProviderTimeoutException() {
            super("payment provider timed out");
        }
    }

    /** Refused without charging. */
    final class ProviderUnavailableException extends Exception {
        private static final long serialVersionUID = 1L;

        /** Creates it. */
        public ProviderUnavailableException() {
            super("payment provider unavailable");
        }
    }
}
