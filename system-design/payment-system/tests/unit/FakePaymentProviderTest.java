package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ChargeStatus;
import com.tutorials.payments.psp.FakePaymentProvider;
import com.tutorials.payments.psp.FakePaymentProvider.Behavior;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderTimeoutException;
import com.tutorials.payments.psp.ProviderUnavailableException;
import com.tutorials.payments.reconciliation.SettlementLine;
import com.tutorials.payments.support.ManualClock;
import com.tutorials.payments.webhook.WebhookSigner;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 3: the scripted provider, which deduplicates on the idempotency key
 * like real ones.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FakePaymentProviderTest {

    private final ManualClock clock = new ManualClock(Instant.parse("2026-05-01T09:00:00Z"));
    private final FakePaymentProvider psp = new FakePaymentProvider(clock, new WebhookSigner("whsec_test"),
            clock::advance, Duration.ofSeconds(10));
    private final ChargeRequest req = new ChargeRequest("pay_1", 2000, "USD", "tok_visa");

    @Test
    void theSameKeyReturnsTheOriginalChargeInsteadOfChargingAgain() {
        ProviderCharge first = psp.charge(req);
        ProviderCharge again = psp.charge(req);
        assertEquals(first, again);
        assertEquals(1, psp.chargesCreated());
        assertEquals(2, psp.calls());
    }

    @Test
    void aTimeoutAfterProcessingChargedTheCardEvenThoughTheCallerHeardNothing() {
        psp.script(Behavior.TIMEOUT_AFTER_PROCESSING);
        assertThrows(ProviderTimeoutException.class, () -> psp.charge(req));
        assertEquals(Instant.parse("2026-05-01T09:00:10Z"), clock.instant()); // the caller waited 10 s
        assertTrue(psp.lookup("pay_1").isPresent());
        assertEquals("ch_1", psp.charge(req).chargeId()); // the retry gets the same charge
        assertEquals(1, psp.chargesCreated());
    }

    @Test
    void aTimeoutBeforeProcessingOrA503ChargesNothing() {
        psp.script(Behavior.TIMEOUT_BEFORE_PROCESSING, Behavior.UNAVAILABLE, Behavior.DECLINE);
        assertThrows(ProviderTimeoutException.class, () -> psp.charge(req));
        assertThrows(ProviderUnavailableException.class, () -> psp.charge(req));
        assertFalse(psp.lookup("pay_1").isPresent());
        ProviderCharge declined = psp.charge(req);
        assertEquals(ChargeStatus.DECLINED, declined.status());
        assertEquals("card_declined", declined.declineCode());
    }

    @Test
    void refundsAreDeduplicatedAndCannotExceedTheCharge() {
        ProviderCharge c = psp.charge(req);
        assertEquals("re_1", psp.refund("r1", c.chargeId(), 1500).refundId());
        assertEquals("re_1", psp.refund("r1", c.chargeId(), 1500).refundId());
        assertThrows(IllegalArgumentException.class, () -> psp.refund("r2", c.chargeId(), 501));
        assertEquals("re_2", psp.refund("r2", c.chargeId(), 500).refundId());
    }

    @Test
    void theSettlementReportListsSuccessfulChargesWithFeesAndRefunds() {
        psp.charge(req);
        psp.script(Behavior.DECLINE);
        psp.charge(new ChargeRequest("pay_2", 5000, "USD", "tok"));
        psp.refund("r1", "ch_1", 700);
        List<SettlementLine> lines = psp.settlementReport();
        assertEquals(List.of(
                new SettlementLine("ch_1", "pay_1", SettlementLine.Type.CHARGE, 2000, 60, "USD"),
                new SettlementLine("re_1", "pay_1", SettlementLine.Type.REFUND, 700, 0, "USD")), lines);
        assertEquals(60, FakePaymentProvider.fee(2000)); // 2.0% = 40, + 20
    }
}
