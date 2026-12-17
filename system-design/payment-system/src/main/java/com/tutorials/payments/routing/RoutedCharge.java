package com.tutorials.payments.routing;

import com.tutorials.payments.psp.ProviderCharge;
import java.util.List;

/**
 * The router's final answer for one payment.
 *
 * @param status        what happened
 * @param psp           the provider that holds the charge (or, for UNKNOWN, the one the
 *                      payment is pinned to); null when no provider took it
 * @param charge        the charge, when there is one
 * @param attempts      charge calls made
 * @param statusQueries status queries made
 * @param trail         one line per step, for logs and the golden files
 *
 * @author Animesh Kumar Dubey
 */
public record RoutedCharge(Status status, String psp, ProviderCharge charge, int attempts, int statusQueries,
                           List<String> trail) {

    /** Outcome of routing one payment. */
    public enum Status {
        /** Charged. */
        SUCCEEDED,
        /** The card was declined: an answer, never retried elsewhere. */
        DECLINED,
        /** Nothing was charged anywhere (every provider refused or was open): safe to retry later. */
        FAILED,
        /** A provider timed out and its status could not be read: pinned to it until a status query answers. */
        UNKNOWN
    }
}
