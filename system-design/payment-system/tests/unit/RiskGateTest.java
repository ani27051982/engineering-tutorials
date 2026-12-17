package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.risk.RiskDecision;
import com.tutorials.payments.risk.RiskGate;
import com.tutorials.payments.risk.RiskRequest;
import com.tutorials.payments.risk.SimulatedRiskService;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The fraud check runs inside a strict time budget, with a fallback decision.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RiskGateTest {

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");
    private final SimulatedRiskService service = new SimulatedRiskService(Duration.ofMillis(20), 0, 1);
    private final RiskGate gate = new RiskGate(service, Duration.ofMillis(150), 5_000);

    private static RiskRequest req(long amount, String token) {
        return new RiskRequest("pay_1", "m_1", amount, "USD", token);
    }

    @Test
    void anAnswerInsideTheBudgetIsUsed() {
        assertEquals(RiskDecision.APPROVE, gate.check(req(2_000, "tok_visa"), NOW).decision());
        assertEquals(RiskDecision.DECLINE, gate.check(req(2_000, "tok_fraud"), NOW).decision());
        RiskGate.Outcome review = gate.check(req(2_000, "tok_risky"), NOW);
        assertEquals(RiskDecision.REVIEW, review.decision());
        assertFalse(review.fallback());
        assertEquals(20_000, review.waitedMicros());
    }

    @Test
    void aLateAnswerIsIgnoredAndTheFallbackApprovesSmallAmountsAndReviewsLargeOnes() {
        service.scriptLatency(Duration.ofMillis(900), Duration.ofMillis(900), Duration.ofMillis(900));
        RiskGate.Outcome small = gate.check(req(5_000, "tok_visa"), NOW);
        RiskGate.Outcome large = gate.check(req(5_001, "tok_visa"), NOW);
        RiskGate.Outcome fraud = gate.check(req(100, "tok_fraud"), NOW);
        assertEquals(RiskDecision.APPROVE, small.decision());
        assertEquals(RiskDecision.REVIEW, large.decision());
        assertTrue(small.fallback() && large.fallback());
        assertEquals(150_000, small.waitedMicros(), "we wait the budget, never the slow answer");
        // The fallback cannot see the score: a small fraudulent payment gets through. That
        // is the price of the budget, so the limit is kept low and the decision is logged.
        assertEquals(RiskDecision.APPROVE, fraud.decision());
        assertEquals(3, gate.fallbacks());
    }

    @Test
    void anErrorFromTheRiskServiceAlsoUsesTheFallback() {
        RiskGate broken = new RiskGate((r, now) -> {
            throw new IllegalStateException("feature store down");
        }, Duration.ofMillis(150), 5_000);
        RiskGate.Outcome o = broken.check(req(9_000, "tok_visa"), NOW);
        assertEquals(RiskDecision.REVIEW, o.decision());
        assertTrue(o.reason().startsWith("risk service error"));
    }
}
