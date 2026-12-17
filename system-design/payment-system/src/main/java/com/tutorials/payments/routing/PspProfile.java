package com.tutorials.payments.routing;

/**
 * How a simulated provider behaves during some period: the chance of each outcome and
 * its latency. Rates are fractions of calls; what is left over is a normal answer
 * (succeeded, or declined at {@code declineRate}).
 *
 * @param declineRate           card declined (a real answer: never retried)
 * @param unavailableRate       refused before processing (HTTP 503): safe to send elsewhere
 * @param blackholeRate         request lost before processing, no answer: the caller times out
 * @param slowRate              processed, but the answer comes after the caller's timeout:
 *                              the card <em>is</em> charged while the caller sees a timeout
 * @param medianLatencyMicros   median latency of an answer
 * @param latencySigma          spread of the log-normal latency (0.5 gives p99 about 3.2 x median)
 * @param statusUnavailableRate status queries that fail (the provider's status API is down too)
 *
 * @author Animesh Kumar Dubey
 */
public record PspProfile(double declineRate, double unavailableRate, double blackholeRate, double slowRate,
                         long medianLatencyMicros, double latencySigma, double statusUnavailableRate) {

    /**
     * A healthy provider: 3% declines, 0.2% refusals, almost no lost answers.
     *
     * @param medianMillis median answer time
     * @return the profile
     */
    public static PspProfile healthy(long medianMillis) {
        return new PspProfile(0.03, 0.002, 0.0005, 0.0005, medianMillis * 1000, 0.5, 0.0);
    }

    /** @return a provider that answers every call at once with a success (tests and demos) */
    public static PspProfile perfect() {
        return new PspProfile(0, 0, 0, 0, 1_000, 0, 0);
    }
}
