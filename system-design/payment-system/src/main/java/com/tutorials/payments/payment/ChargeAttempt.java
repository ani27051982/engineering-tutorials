package com.tutorials.payments.payment;

import java.time.Instant;

/**
 * One call to the provider.
 *
 * @param number        attempt number, from 1
 * @param at            when it was made
 * @param outcome       {@code succeeded}, {@code declined}, {@code timeout}, {@code unavailable} or
 *                      {@code error} (the call broke in a way we did not expect)
 * @param backoffMillis wait before the next attempt (0 if none followed)
 *
 * @author Animesh Kumar Dubey
 */
public record ChargeAttempt(int number, Instant at, String outcome, long backoffMillis) {
}
