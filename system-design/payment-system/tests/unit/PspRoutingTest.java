package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.routing.CircuitBreaker;
import com.tutorials.payments.routing.PspProfile;
import com.tutorials.payments.routing.PspRouter;
import com.tutorials.payments.routing.RoutedCharge;
import com.tutorials.payments.routing.SimulatedPsp;
import com.tutorials.payments.routing.SimulatedPsp.Scripted;
import com.tutorials.payments.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Provider routing: cost and health ranking, circuit breakers, and the unknown-outcome
 * path that asks before it retries anywhere else.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PspRoutingTest {

    private final ManualClock clock = new ManualClock(Instant.parse("2026-11-27T12:00:00Z"));
    private final SimulatedPsp a = new SimulatedPsp("psp_a", 180, 20, Duration.ofSeconds(5), PspProfile.perfect(), 1);
    private final SimulatedPsp b = new SimulatedPsp("psp_b", 220, 20, Duration.ofSeconds(5), PspProfile.perfect(), 2);

    private PspRouter router(PspRouter.Policy policy) {
        return new PspRouter(List.of(b, a), PspRouter.Settings.standard().withPolicy(policy));
    }

    private RoutedCharge charge(PspRouter r, String key) {
        return r.charge(new ChargeRequest(key, 10_000, "USD", "tok_visa"), clock, clock::advance);
    }

    @Test
    void theCheapestHealthyProviderGoesFirst() {
        PspRouter r = router(PspRouter.Policy.SAFE);
        assertEquals(List.of("psp_a", "psp_b"), r.rank(10_000, clock.instant()).stream().map(p -> p.name()).toList());
        RoutedCharge c = charge(r, "pay_1");
        assertEquals(RoutedCharge.Status.SUCCEEDED, c.status());
        assertEquals("psp_a", c.psp());
    }

    @Test
    void aRefusedCallFailsOverAtOnceBecauseNothingWasCharged() {
        PspRouter r = router(PspRouter.Policy.SAFE);
        a.script(Scripted.UNAVAILABLE);
        RoutedCharge c = charge(r, "pay_1");
        assertEquals("psp_b", c.psp());
        assertEquals(2, c.attempts());
        assertEquals(0, c.statusQueries());
        assertTrue(a.chargeFor("pay_1").isEmpty());
    }

    @Test
    void aTimeoutAfterProcessingIsResolvedByAStatusQueryNotARetry() {
        PspRouter r = router(PspRouter.Policy.SAFE);
        a.script(Scripted.SLOW);
        RoutedCharge c = charge(r, "pay_1");
        assertEquals(RoutedCharge.Status.SUCCEEDED, c.status());
        assertEquals("psp_a", c.psp());
        assertEquals(1, c.attempts());
        assertEquals(1, c.statusQueries());
        assertEquals(0, b.calls(), "psp_b never called: the card was already charged at psp_a");
        assertTrue(c.trail().contains("psp_a: timed out, outcome unknown"));
    }

    @Test
    void aTimeoutBeforeProcessingClosesTheKeyAndOnlyThenFailsOver() {
        PspRouter r = router(PspRouter.Policy.SAFE);
        a.script(Scripted.BLACKHOLE);
        RoutedCharge c = charge(r, "pay_1");
        assertEquals("psp_b", c.psp());
        assertTrue(c.trail().contains("psp_a: status query: never processed, key closed"));
        // A late copy of the lost request reaching psp_a now is refused, so no second charge.
        assertTrue(a.chargeFor("pay_1").isEmpty());
        assertEquals(1, b.successfulCharges() + a.successfulCharges());
    }

    @Test
    void whenTheStatusApiIsDownTooThePaymentIsUnknownAndPinnedToThatProvider() {
        PspRouter r = router(PspRouter.Policy.SAFE);
        a.script(Scripted.SLOW);
        a.scriptStatus(false, false, false);
        RoutedCharge c = charge(r, "pay_1");
        assertEquals(RoutedCharge.Status.UNKNOWN, c.status());
        assertEquals("psp_a", c.psp());
        assertEquals(3, c.statusQueries());
        assertEquals(0, b.calls());
        // Later, the sweeper asks the pinned provider.
        assertEquals("psp_a_ch_1", r.statusOf("psp_a", "pay_1", clock.instant()).orElseThrow().chargeId());
    }

    @Test
    void blindRetryOnTimeoutChargesTheCardTwice() {
        PspRouter r = router(PspRouter.Policy.BLIND_RETRY_ON_TIMEOUT);
        a.script(Scripted.SLOW);
        RoutedCharge c = charge(r, "pay_1");
        assertEquals("psp_b", c.psp());
        assertTrue(a.chargeFor("pay_1").isPresent());
        assertTrue(b.chargeFor("pay_1").isPresent());
    }

    @Test
    void aBreakerOpensAfterHalfTheWindowFailsAndProbesAfterTheCoolDown() {
        CircuitBreaker cb = CircuitBreaker.standard();
        Instant t = clock.instant();
        for (int i = 0; i < 10; i++) {
            assertTrue(cb.tryAcquire(t));
            cb.record(t, i % 2 == 0, cb.generation());
        }
        assertEquals(CircuitBreaker.State.OPEN, cb.state());
        assertFalse(cb.tryAcquire(t.plusSeconds(1)));
        assertTrue(cb.tryAcquire(t.plusSeconds(6)), "half open after 5 s");
        assertEquals(CircuitBreaker.State.HALF_OPEN, cb.state());
        for (int i = 0; i < 3; i++) {
            cb.record(t.plusSeconds(6), true, cb.generation());
            if (i < 2) {
                assertTrue(cb.tryAcquire(t.plusSeconds(6)));
            }
        }
        assertEquals(CircuitBreaker.State.CLOSED, cb.state());
        assertEquals(1, cb.opens());
    }

    private static final PspProfile DOWN = new PspProfile(0, 1.0, 0, 0, 1_000, 0, 0);

    @Test
    void anOpenBreakerIsSkippedWithoutSpendingACall() {
        // Health ranking off (healthy line 0), so only the breaker keeps psp_a out.
        PspRouter r = new PspRouter(List.of(a, b), new PspRouter.Settings(0.0, 0.1, Duration.ofMillis(500), 3,
                Duration.ofSeconds(2), true, PspRouter.Policy.SAFE));
        a.degrade(clock.instant(), clock.instant().plusSeconds(3600), DOWN);
        for (int i = 0; i < 10; i++) {
            assertEquals("psp_b", charge(r, "pay_" + i).psp());
        }
        assertEquals(CircuitBreaker.State.OPEN, r.breaker("psp_a").state());
        long callsBefore = a.calls();
        RoutedCharge c = charge(r, "pay_next");
        assertEquals("psp_b", c.psp());
        assertEquals(1, c.attempts());
        assertEquals(List.of("psp_b"), r.rank(10_000, clock.instant()).stream().map(p -> p.name()).toList(),
                "an open breaker takes the provider out of the plan");
        assertEquals(callsBefore, a.calls());
        clock.advance(Duration.ofSeconds(6));
        assertEquals(List.of("psp_a", "psp_b"), r.rank(10_000, clock.instant()).stream().map(p -> p.name()).toList(),
                "after the cool-down it is offered trial calls again");
    }

    @Test
    void anUnhealthyProviderDropsToLastAndHealsWithTimeSoItIsTriedAgain() {
        PspRouter r = router(PspRouter.Policy.SAFE);
        a.degrade(clock.instant(), clock.instant().plusSeconds(10), DOWN);
        for (int i = 0; i < 5; i++) {
            assertEquals("psp_b", charge(r, "pay_" + i).psp());
        }
        assertTrue(r.health("psp_a", clock.instant()) < 0.8);
        assertEquals(3, a.calls(), "after three refusals psp_a is ranked last and no longer called first");
        assertEquals("psp_b", r.rank(10_000, clock.instant()).get(0).name());
        clock.advance(Duration.ofSeconds(30));
        assertEquals("psp_a", r.rank(10_000, clock.instant()).get(0).name());
        assertEquals("psp_a", charge(r, "pay_later").psp());
    }
}
