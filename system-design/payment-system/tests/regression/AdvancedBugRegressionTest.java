package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.checkout.NotificationService.Email;
import com.tutorials.payments.checkout.OrderStatus;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.routing.PspRouter;
import com.tutorials.payments.routing.RoutedCharge;
import com.tutorials.payments.routing.SimulatedPsp.Scripted;
import com.tutorials.payments.sharding.ShardedLedger;
import com.tutorials.payments.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions for the scale layer. Each test shows the bug with the unsafe setting
 * (where one exists) and proves the shipped setting does not have it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class AdvancedBugRegressionTest {

    @Test
    void bugBlindRetryOnTimeoutChargedTheCardAtTwoProviders() {
        CheckoutWorld blind = new CheckoutWorld(true, PspRouter.Policy.BLIND_RETRY_ON_TIMEOUT);
        blind.pspA.script(Scripted.SLOW);
        blind.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertEquals(1, blind.pspA.successfulCharges());
        assertEquals(1, blind.pspB.successfulCharges(), "the bug: charged twice");

        CheckoutWorld safe = new CheckoutWorld();
        safe.pspA.script(Scripted.SLOW);
        safe.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertEquals(1, safe.pspA.successfulCharges() + safe.pspB.successfulCharges());
    }

    @Test
    void bugConsumerWithoutInboxSentTheConfirmationEmailTwiceOnRedelivery() {
        CheckoutWorld noInbox = new CheckoutWorld(false, PspRouter.Policy.SAFE);
        noInbox.system.relay().crashAfterPublish(m -> m.type().equals("SendNotification"));
        noInbox.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertEquals(2, noInbox.system.notifications().sentFor("o-1").size(), "the bug: two emails");

        CheckoutWorld inbox = new CheckoutWorld();
        inbox.system.relay().crashAfterPublish(m -> m.type().equals("SendNotification"));
        inbox.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertEquals(List.of("order_confirmed"),
                inbox.system.notifications().sentFor("o-1").stream().map(Email::template).toList());
    }

    @Test
    void bugCrashBetweenLegsLeftMoneyInClearingUntilRecoveryRan() {
        ShardedLedger ledger = new ShardedLedger(new ManualClock(Instant.parse("2026-11-27T12:00:00Z")), 4);
        String from = ledger.merchantAccount("m_1", "USD");
        String to = null;
        for (int i = 2; to == null; i++) {
            String c = ledger.merchantAccount("m_" + i, "USD");
            if (ledger.shardOf(c) != ledger.shardOf(from)) {
                to = c;
            }
        }
        String target = to;
        ledger.capture("pay_1", "ch_1", "m_1", "USD", 10_000, 320);
        ledger.crashBetweenLegs(id -> true);
        assertThrows(ShardedLedger.SimulatedCrash.class, () -> ledger.move("mv-1", from, target, 5_000, "USD"));
        assertEquals(5_000, ledger.clearingBalance("USD"));
        assertEquals(0, ledger.balance(target));
        ledger.crashBetweenLegs(id -> false);
        ledger.move("mv-1", from, target, 5_000, "USD"); // a retry by id posts nothing twice
        assertEquals(1, ledger.completeInFlightMoves());
        assertEquals(0, ledger.clearingBalance("USD"));
        assertEquals(5_000, ledger.balance(target));
        assertEquals(4_680, ledger.balance(from));
    }

    @Test
    void bugPayoutReadOnlyTheMainRowOfASplitMerchantAndUnderpaid() {
        ShardedLedger ledger = new ShardedLedger(new ManualClock(Instant.parse("2026-11-27T12:00:00Z")), 4);
        String hot = ledger.merchantAccount("m_hot", "USD");
        ledger.splitHotAccount(hot, 8);
        for (int i = 0; i < 10; i++) {
            ledger.capture("pay_" + i, "ch_" + i, "m_hot", "USD", 1_000, 59);
        }
        assertNotEquals(9_410, ledger.balance(hot), "the bug: main row alone is stale");
        assertEquals(9_410, ledger.exactBalance(hot));
        ledger.rollUp(hot);
        assertEquals(9_410, ledger.balance(hot));
    }

    @Test
    void bugFailoverAfterATimeoutBeforeClosingTheKeyLetTheLateRequestChargeToo() {
        CheckoutWorld w = new CheckoutWorld();
        w.pspA.script(Scripted.BLACKHOLE);
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertEquals("psp_b", w.system.payments().paymentForOrder("o-1").orElseThrow().psp());
        // The lost request now reaches psp_a late, with the same key: refused, not charged.
        w.pspA.script(Scripted.OK);
        assertEquals(com.tutorials.payments.routing.PspAttempt.Kind.UNAVAILABLE, w.pspA.attempt(
                new ChargeRequest("pay_o-1", 2_000, "USD", "tok_visa"), w.clock.instant()).kind());
        assertEquals(0, w.pspA.successfulCharges());
    }

    @Test
    void bugSlowRiskServiceStalledEveryCheckoutForItsFullLatency() {
        CheckoutWorld w = new CheckoutWorld();
        w.riskService.scriptLatency(Duration.ofSeconds(4));
        Instant before = w.clock.instant();
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertTrue(Duration.between(before, w.clock.instant()).toMillis() < 200, "waited the 150 ms budget only");
        assertEquals(OrderStatus.CONFIRMED, w.system.orders().order("o-1").status());
    }

    @Test
    void bugCaptureAfterOrderExpiryKeptTheCustomersMoney() {
        CheckoutWorld w = new CheckoutWorld();
        w.pspA.script(Scripted.SLOW);
        w.pspA.scriptStatus(false, false, false);
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        w.system.expire(Duration.ofSeconds(5));
        w.system.sweep();
        assertEquals(OrderStatus.CANCELLED_REFUNDED, w.system.orders().order("o-1").status());
        assertEquals(1, w.ledger.transactionsFor("pay_o-1").stream()
                .filter(p -> p.tx().kind().equals("REFUND")).count());
        assertEquals(-88, w.ledger.balance(Accounts.merchantPayable("m_1", "USD")),
                "the merchant keeps nothing but pays our fee, as with any refund here");
    }

    @Test
    void bugRoutingIgnoredUnknownPinAndAskedTheOtherProvider() {
        CheckoutWorld w = new CheckoutWorld();
        w.pspA.script(Scripted.SLOW);
        w.pspA.scriptStatus(false, false, false);
        RoutedCharge c = w.router.charge(new ChargeRequest("pay_x", 2_000, "USD", "tok_visa"), w.clock,
                w.clock::advance);
        assertEquals(RoutedCharge.Status.UNKNOWN, c.status());
        assertEquals("psp_a", c.psp());
        assertEquals(0, w.pspB.calls() + w.pspB.statusQueries());
    }
}
