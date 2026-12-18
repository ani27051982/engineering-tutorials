package com.tutorials.parking.payment;

/**
 * What {@link PaymentService#charge} concluded.
 *
 * @param status      what happened
 * @param chargeId    provider charge id when charged
 * @param amountMinor amount charged
 * @param attempts    calls made to the provider
 * @param timeouts    calls that timed out
 * @param replayed    the provider answered from its key store (a retry found the earlier charge)
 * @author Animesh Kumar Dubey
 */
public record PaymentOutcome(Status status, String chargeId, long amountMinor, int attempts, int timeouts,
                             boolean replayed) {

    /** Outcome kinds. */
    public enum Status {
        /** Money taken. */
        CHARGED,
        /** Card declined; nothing taken. */
        DECLINED,
        /** Every attempt timed out: the charge may have happened. Retry later with the same key. */
        UNKNOWN,
        /** Provider refused every attempt; nothing taken. */
        UNAVAILABLE
    }
}
