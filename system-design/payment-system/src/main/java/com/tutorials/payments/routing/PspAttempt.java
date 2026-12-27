package com.tutorials.payments.routing;

import com.tutorials.payments.psp.ProviderCharge;

/**
 * What one call to a provider looked like from the caller's side.
 *
 * @param kind          answered, refused, or timed out
 * @param charge        the charge when answered (succeeded or declined), else null
 * @param latencyMicros how long the caller waited (the timeout when it timed out)
 *
 * @author Animesh Kumar Dubey
 */
public record PspAttempt(Kind kind, ProviderCharge charge, long latencyMicros) {

    /** The three things a caller can observe. */
    public enum Kind {
        /** The provider answered: succeeded or declined. */
        ANSWERED,
        /** Refused before processing (503, connection refused, breaker open): nothing charged. */
        UNAVAILABLE,
        /** No answer within the timeout (or a broken call): the card may or may not have been charged. */
        TIMED_OUT
    }
}
