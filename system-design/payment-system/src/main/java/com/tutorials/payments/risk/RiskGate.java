package com.tutorials.payments.risk;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Calls the risk service with a strict time budget and falls back to a rule when the
 * answer is late or the call fails.
 *
 * <p>Checkout latency is money: every extra second loses customers, and a risk model that
 * is slow for a minute must not stop all payments for that minute. So the gate waits at
 * most {@code budget}. An answer in time is used as it is. A late answer or an error gives
 * the <b>fallback decision</b>: small payments ({@code amountMinor <= allowUnderMinor})
 * are approved, because the expected fraud loss is smaller than the lost sales; larger
 * ones go to REVIEW, held and charged later if a person or the model approves them.
 *
 * <p>In production the budget is a future's timeout ({@code orTimeout}); here the service
 * reports its latency and the gate compares, so the same code runs on a virtual clock.
 *
 * @author Animesh Kumar Dubey
 */
public final class RiskGate {

    /**
     * The gate's decision.
     *
     * @param decision     what to do with the payment
     * @param fallback     true when the risk service did not answer in time
     * @param waitedMicros how long the gate waited (never more than the budget)
     * @param reason       score or why the fallback was used
     */
    public record Outcome(RiskDecision decision, boolean fallback, long waitedMicros, String reason) {
    }

    private final RiskService service;
    private final long budgetMicros;
    private final long allowUnderMinor;
    private final AtomicLong fallbacks = new AtomicLong();
    private final AtomicLong checks = new AtomicLong();

    /**
     * @param service         the risk service
     * @param budget          longest wait for an answer
     * @param allowUnderMinor fallback approves amounts up to this, reviews larger ones
     */
    public RiskGate(RiskService service, Duration budget, long allowUnderMinor) {
        this.service = service;
        this.budgetMicros = budget.toNanos() / 1000;
        this.allowUnderMinor = allowUnderMinor;
    }

    /**
     * Decides within the budget.
     *
     * @param request the payment
     * @param now     when the check starts
     * @return the decision
     */
    public Outcome check(RiskRequest request, Instant now) {
        checks.incrementAndGet();
        RiskVerdict v;
        try {
            v = service.assess(request, now);
        } catch (RuntimeException e) {
            return fallback(request, 0, "risk service error: " + e.getMessage());
        }
        if (v.latencyMicros() > budgetMicros) {
            return fallback(request, budgetMicros, "no answer within " + budgetMicros / 1000 + " ms");
        }
        return new Outcome(v.decision(), false, v.latencyMicros(), "score " + v.score());
    }

    private Outcome fallback(RiskRequest r, long waited, String why) {
        fallbacks.incrementAndGet();
        boolean small = r.amountMinor() <= allowUnderMinor;
        return new Outcome(small ? RiskDecision.APPROVE : RiskDecision.REVIEW, true, waited,
                why + (small ? ": fallback approves up to " : ": fallback reviews above ") + allowUnderMinor);
    }

    /** @return checks that used the fallback */
    public long fallbacks() {
        return fallbacks.get();
    }

    /** @return checks made */
    public long checks() {
        return checks.get();
    }

    /** @return the budget in microseconds */
    public long budgetMicros() {
        return budgetMicros;
    }
}
