package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.parking.core.Rand;
import com.tutorials.parking.payment.FakeProvider;
import com.tutorials.parking.payment.IdempotencyStore;
import com.tutorials.parking.payment.PaymentOutcome;
import com.tutorials.parking.payment.PaymentService;
import com.tutorials.parking.payment.Sleeper;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Provider idempotency keys, retries with full-jitter backoff, and the request-level
 * idempotency store.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PaymentTest {

    private final Sleeper.Virtual sleeper = new Sleeper.Virtual();

    private PaymentService service(FakeProvider p, boolean freshKey) {
        return new PaymentService(p, sleeper, new Rand(3), 3, 200_000, freshKey);
    }

    @Test
    void aTimeoutAfterChargingIsAnsweredFromTheProviderKeyOnRetry() {
        FakeProvider p = new FakeProvider(new Rand(1), sleeper, 0, 2_000_000);
        p.faults().timeoutAfterCharge = 0.5;
        PaymentService s = service(p, false);
        for (int i = 0; i < 200; i++) {
            PaymentOutcome o = s.charge("t" + i + ":pay-1", 700);
            assertTrue(o.status() == PaymentOutcome.Status.CHARGED || o.status() == PaymentOutcome.Status.UNKNOWN);
        }
        assertEquals(0, p.doubleCharges());
        assertTrue(p.replays() > 50, "retries were answered with the earlier charge");
    }

    @Test
    void aFreshKeyPerRetryChargesAgain() {
        FakeProvider p = new FakeProvider(new Rand(1), sleeper, 0, 2_000_000);
        p.faults().timeoutAfterCharge = 0.5;
        PaymentService s = service(p, true);
        for (int i = 0; i < 200; i++) {
            s.charge("t" + i + ":pay-1", 700);
        }
        assertTrue(p.doubleCharges() > 50, "double charges: " + p.doubleCharges());
    }

    @Test
    void outcomesAndBackoffAreBounded() {
        FakeProvider p = new FakeProvider(new Rand(1), sleeper, 0, 2_000_000);
        p.faults().timeoutBeforeCharge = 1.0;
        sleeper.take();
        PaymentOutcome o = service(p, false).charge("a", 100);
        assertEquals(PaymentOutcome.Status.UNKNOWN, o.status(), "timeouts: the outcome is unknown");
        assertEquals(3, o.timeouts());
        long spent = sleeper.take();
        // 3 timeouts of 2 s plus backoff drawn from [0, 200 ms) and [0, 400 ms)
        assertTrue(spent >= 6_000_000 && spent < 6_600_000, "spent " + spent);
        p.faults().clear();
        p.faults().down = true;
        assertEquals(PaymentOutcome.Status.UNAVAILABLE, service(p, false).charge("b", 100).status());
        p.faults().clear();
        p.faults().decline = 1.0;
        assertEquals(PaymentOutcome.Status.DECLINED, service(p, false).charge("c", 100).status());
        assertEquals(0, p.charges());
    }

    @Test
    void idempotencyStoreLifecycle() {
        IdempotencyStore s = new IdempotencyStore(60_000);
        assertEquals(IdempotencyStore.Begin.NEW, s.begin("k", "fp", 0));
        assertEquals(IdempotencyStore.Begin.IN_PROGRESS, s.begin("k", "fp", 1));
        s.complete("k", new IdempotencyStore.Stored(200, Map.of("result", "EXITED")));
        assertEquals(IdempotencyStore.Begin.REPLAY, s.begin("k", "fp", 2));
        assertEquals(200, s.answer("k").status());
        assertEquals(IdempotencyStore.Begin.MISMATCH, s.begin("k", "other", 3));
        assertEquals(IdempotencyStore.Begin.NEW, s.begin("k", "fp", 60_001), "expired after the TTL");
        s.abandon("k");
        assertEquals(IdempotencyStore.Begin.NEW, s.begin("k", "fp", 60_002), "an abandoned key can be retried");
    }
}
