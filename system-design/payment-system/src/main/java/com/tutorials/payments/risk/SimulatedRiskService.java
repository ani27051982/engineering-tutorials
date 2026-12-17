package com.tutorials.payments.risk;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.SplittableRandom;

/**
 * A rule-based stand-in for a fraud model, with seeded log-normal latency that can be made
 * slow for a window of time.
 *
 * <p>Score: card token {@code tok_fraud} scores 95, {@code tok_risky} 75; otherwise the
 * score grows with the amount (above 1,000.00 scores 72). At least 90 declines, at least
 * 70 reviews, anything else approves.
 *
 * @author Animesh Kumar Dubey
 */
public final class SimulatedRiskService implements RiskService {

    private final long medianMicros;
    private final double sigma;
    private final SplittableRandom random;
    private final Deque<Long> scriptedLatencies = new ArrayDeque<>();
    private Instant slowFrom = Instant.MAX;
    private Instant slowTo = Instant.MAX;
    private long slowMedianMicros;

    /**
     * @param median median answer time
     * @param sigma  log-normal spread
     * @param seed   random seed
     */
    public SimulatedRiskService(Duration median, double sigma, long seed) {
        this.medianMicros = median.toNanos() / 1000;
        this.sigma = sigma;
        this.random = new SplittableRandom(seed);
    }

    /**
     * Makes the service slow (a GC storm, a cold model, an overloaded feature store).
     *
     * @param from   start
     * @param to     end (exclusive)
     * @param median median answer time meanwhile
     * @return this
     */
    public synchronized SimulatedRiskService slowDuring(Instant from, Instant to, Duration median) {
        this.slowFrom = from;
        this.slowTo = to;
        this.slowMedianMicros = median.toNanos() / 1000;
        return this;
    }

    /**
     * Forces the latency of the next calls (tests).
     *
     * @param latencies in call order
     * @return this
     */
    public synchronized SimulatedRiskService scriptLatency(Duration... latencies) {
        for (Duration d : List.of(latencies)) {
            scriptedLatencies.add(d.toNanos() / 1000);
        }
        return this;
    }

    @Override
    public synchronized RiskVerdict assess(RiskRequest r, Instant now) {
        long median = !now.isBefore(slowFrom) && now.isBefore(slowTo) ? slowMedianMicros : medianMicros;
        double u1 = Math.max(random.nextDouble(), 1e-12);
        double u2 = random.nextDouble();
        double g = StrictMath.sqrt(-2 * StrictMath.log(u1)) * StrictMath.cos(2 * Math.PI * u2);
        long latency = scriptedLatencies.isEmpty() ? Math.max(1, Math.round(median * StrictMath.exp(sigma * g)))
                : scriptedLatencies.removeFirst();
        int score = score(r);
        RiskDecision d = score >= 90 ? RiskDecision.DECLINE : score >= 70 ? RiskDecision.REVIEW : RiskDecision.APPROVE;
        return new RiskVerdict(d, score, latency);
    }

    /**
     * @param r a payment
     * @return its score, 0 to 100
     */
    public static int score(RiskRequest r) {
        if (r.cardToken().equals("tok_fraud")) {
            return 95;
        }
        if (r.cardToken().equals("tok_risky")) {
            return 75;
        }
        if (r.amountMinor() > 100_000) {
            return 72;
        }
        return (int) Math.min(60, 5 + r.amountMinor() / 2_000);
    }
}
