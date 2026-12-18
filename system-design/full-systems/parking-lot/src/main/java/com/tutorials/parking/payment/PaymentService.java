package com.tutorials.parking.payment;

import com.tutorials.parking.core.Rand;

/**
 * Charges with retries that can never double charge: every attempt for one intent sends the
 * same provider idempotency key, so a retry after a lost answer gets the original charge back.
 * Retries back off exponentially with full jitter (a random wait between 0 and
 * {@code base * 2^attempt}), so a provider hiccup does not turn twenty exit gates into a
 * synchronized retry storm.
 *
 * <p>{@code freshKeyPerRetry} reproduces the classic bug: a new key per attempt. After a
 * timeout-after-charge the retry charges the card a second time (bug test
 * {@code bugRetryWithAFreshIdempotencyKeyChargedTheDriverTwice}).
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentService {

    private final PaymentProvider provider;
    private final Sleeper sleeper;
    private final Rand jitter;
    private final int maxAttempts;
    private final long baseBackoffMicros;
    private final boolean freshKeyPerRetry;

    /**
     * @param provider          provider
     * @param sleeper           where backoff goes
     * @param jitter            random source for the jitter
     * @param maxAttempts       attempts per call (at least 1)
     * @param baseBackoffMicros first backoff ceiling
     * @param freshKeyPerRetry  the bug: a new idempotency key on each retry
     */
    public PaymentService(PaymentProvider provider, Sleeper sleeper, Rand jitter, int maxAttempts,
                          long baseBackoffMicros, boolean freshKeyPerRetry) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
        this.provider = provider;
        this.sleeper = sleeper;
        this.jitter = jitter;
        this.maxAttempts = maxAttempts;
        this.baseBackoffMicros = baseBackoffMicros;
        this.freshKeyPerRetry = freshKeyPerRetry;
    }

    /**
     * Charges an intent.
     *
     * @param intentKey   the intent's idempotency key (ticket and payment number)
     * @param amountMinor amount
     * @return the outcome
     */
    public PaymentOutcome charge(String intentKey, long amountMinor) {
        int timeouts = 0;
        int unavailable = 0;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            if (attempt > 0) {
                long ceiling = baseBackoffMicros << Math.min(attempt - 1, 10);
                sleeper.sleep((long) (jitter.next() * ceiling));
            }
            String key = freshKeyPerRetry ? intentKey + "#try" + attempt : intentKey;
            try {
                PaymentProvider.ProviderResult r = provider.charge(key, intentKey, amountMinor);
                if (r.declined()) {
                    return new PaymentOutcome(PaymentOutcome.Status.DECLINED, r.chargeId(), 0, attempt + 1, timeouts,
                            r.replayed());
                }
                return new PaymentOutcome(PaymentOutcome.Status.CHARGED, r.chargeId(), r.amountMinor(), attempt + 1,
                        timeouts, r.replayed());
            } catch (PaymentProvider.ProviderTimeoutException e) {
                timeouts++;
            } catch (PaymentProvider.ProviderUnavailableException e) {
                unavailable++;
            }
        }
        PaymentOutcome.Status s = timeouts > 0 ? PaymentOutcome.Status.UNKNOWN : PaymentOutcome.Status.UNAVAILABLE;
        return new PaymentOutcome(s, null, 0, maxAttempts, timeouts, false);
    }

    /** @return whether this service has the fresh-key bug switched on */
    public boolean freshKeyPerRetry() {
        return freshKeyPerRetry;
    }
}
