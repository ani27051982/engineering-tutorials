package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.PaymentApplication;
import com.tutorials.payments.checkout.CheckoutSystem;
import com.tutorials.payments.checkout.Message;
import com.tutorials.payments.checkout.NotificationService.Email;
import com.tutorials.payments.checkout.OrderStatus;
import com.tutorials.payments.checkout.PaymentParticipant;
import com.tutorials.payments.idempotency.IdempotencyKeyReusedException;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ChargeStatus;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.reconciliation.SettlementLine;
import com.tutorials.payments.routing.CircuitBreaker;
import com.tutorials.payments.routing.PspAttempt;
import com.tutorials.payments.routing.PspRouter;
import com.tutorials.payments.routing.RoutedCharge;
import com.tutorials.payments.routing.RoutingAttempt;
import com.tutorials.payments.routing.SimulatedPsp.Scripted;
import com.tutorials.payments.sharding.ShardedLedger;
import com.tutorials.payments.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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

    private final FaultyPsp.Faults faults = new FaultyPsp.Faults();

    private CheckoutWorld faulty() {
        return new CheckoutWorld(true, PspRouter.Policy.SAFE, psp -> new FaultyPsp(psp, faults));
    }

    private static PaymentParticipant.Payment payment(CheckoutWorld w, String orderId) {
        return w.system.payments().paymentForOrder(orderId).orElseThrow();
    }

    private static long posted(CheckoutWorld w, String orderId, String kind) {
        return w.ledger.transactionsFor("pay_" + orderId).stream().filter(p -> p.tx().kind().equals(kind)).count();
    }

    @Test
    void bugOrderBelowOurFeeWasChargedButNeverBooked() {
        CheckoutWorld w = new CheckoutWorld();
        assertThrows(IllegalArgumentException.class, () -> w.system.checkout("o-1", "m_1", 20, "USD", "tok_visa"));
        assertThrows(IllegalArgumentException.class,
                () -> w.system.checkout("o-1", "m_1", Long.MAX_VALUE, "USD", "tok_visa"));
        assertThrows(IllegalArgumentException.class,
                () -> w.system.checkout("o-1", "m_1", 2_000, "dollars?", "tok_visa"));
        assertEquals(0, w.pspA.calls() + w.pspB.calls());
        assertEquals(List.of(), w.system.orders().orderIds());
    }

    @Test
    void bugSameOrderIdFromAnotherMerchantReturnedTheFirstMerchantsOrder() {
        CheckoutWorld w = new CheckoutWorld();
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertThrows(IdempotencyKeyReusedException.class,
                () -> w.system.checkout("o-1", "m_2", 2_000, "USD", "tok_visa"));
        assertThrows(IdempotencyKeyReusedException.class,
                () -> w.system.checkout("o-1", "m_1", 9_000, "USD", "tok_visa"));
        assertEquals(OrderStatus.CONFIRMED, w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa").status());
        assertEquals(1, w.pspA.calls());
    }

    @Test
    void bugPaymentWhoseProcessDiedInTheProviderCallWasNeverResolved() {
        CheckoutWorld w = faulty();
        faults.dieAfterTheCallTo = "psp_a";
        assertThrows(FaultyPsp.ProcessDied.class, () -> w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa"));
        assertEquals(1, w.pspA.successfulCharges(), "charged, and nobody heard the answer");
        w.system.pump(); // the redelivered command must not charge again
        assertEquals(0, w.system.sweep(), "too early: that call could still be under way");
        w.clock.advance(PaymentParticipant.ABANDONED_AFTER);
        assertEquals(1, w.system.sweep());
        assertEquals(OrderStatus.CONFIRMED, w.system.orders().order("o-1").status());
        assertEquals(1, posted(w, "o-1", "CAPTURE"));
        assertEquals(1, w.pspA.successfulCharges() + w.pspB.successfulCharges());
    }

    @Test
    void bugSweeperDidNotKnowWhichProviderWasBeingCalled() {
        CheckoutWorld w = faulty();
        w.pspA.script(Scripted.UNAVAILABLE); // psp_a refuses, so psp_b is being called when the process dies
        faults.dieAfterTheCallTo = "psp_b";
        assertThrows(FaultyPsp.ProcessDied.class, () -> w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa"));
        assertEquals("psp_b", payment(w, "o-1").psp());
        w.clock.advance(PaymentParticipant.ABANDONED_AFTER);
        w.system.sweep();
        assertEquals(OrderStatus.CONFIRMED, w.system.orders().order("o-1").status());
        assertEquals(0, w.pspA.statusQueries());

        // Died before the request left: the provider says so and closes the key.
        faults.dieBeforeTheCallTo = "psp_a";
        assertThrows(FaultyPsp.ProcessDied.class, () -> w.system.checkout("o-2", "m_1", 2_000, "USD", "tok_visa"));
        w.clock.advance(PaymentParticipant.ABANDONED_AFTER);
        w.system.sweep();
        assertEquals(OrderStatus.CANCELLED, w.system.orders().order("o-2").status());
        assertEquals(1, w.pspA.successfulCharges() + w.pspB.successfulCharges());
    }

    @Test
    void aSlowProcessTheSweeperTookOverFromSendsNothingMore() {
        // The process stands still for longer than ABANDONED_AFTER, then goes on: the sweeper has closed
        // the key at psp_a and failed the payment, so the old attempt must not go on to psp_b.
        CheckoutWorld w = faulty();
        w.pspA.script(Scripted.OK);
        faults.duringTheCall = () -> {
            w.clock.advance(PaymentParticipant.ABANDONED_AFTER);
            assertEquals(1, w.system.payments().resolveUnknown());
        };
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertEquals(0, w.pspA.successfulCharges() + w.pspB.calls());
        assertEquals(OrderStatus.CANCELLED, w.system.orders().order("o-1").status());
        assertEquals(PaymentParticipant.Status.FAILED, payment(w, "o-1").status());
    }

    @Test
    void aSlowProcessTheSweeperTookOverFromHoldsNothingForReview() {
        // As above, but it stands still in the risk check, whose answer is then "review": the payment
        // is final by now and must not come back to life as one that a person can approve.
        CheckoutWorld w = new CheckoutWorld();
        AtomicBoolean slow = new AtomicBoolean(true);
        CheckoutSystem[] self = new CheckoutSystem[1];
        CheckoutSystem s = new CheckoutSystem(w.clock, d -> {
            w.clock.advance(d);
            if (slow.getAndSet(false)) {
                w.clock.advance(PaymentParticipant.ABANDONED_AFTER);
                assertEquals(1, self[0].payments().resolveUnknown());
            }
        }, w.ledger, w.router, w.risk, FeeSchedule.DEFAULT, true);
        self[0] = s;
        s.checkout("o-1", "m_1", 2_000, "USD", "tok_risky");
        assertEquals(PaymentParticipant.Status.FAILED,
                s.payments().paymentForOrder("o-1").orElseThrow().status());
        s.approveReview("o-1");
        assertEquals(OrderStatus.CANCELLED, s.orders().order("o-1").status());
        assertEquals(0, w.pspA.calls() + w.pspB.calls());
    }

    @Test
    void bugPaymentWhoseProcessDiedBeforeAnyCallHeldTheOrderForever() {
        CheckoutWorld w = new CheckoutWorld();
        AtomicBoolean die = new AtomicBoolean(true);
        // The process dies while it waits for the risk service: no provider was called yet.
        CheckoutSystem s = new CheckoutSystem(w.clock, d -> {
            if (die.getAndSet(false)) {
                throw new FaultyPsp.ProcessDied();
            }
            w.clock.advance(d);
        }, w.ledger, w.router, w.risk, FeeSchedule.DEFAULT, true);
        s.orders().setStock("sku-1", 1);
        assertThrows(FaultyPsp.ProcessDied.class, () -> s.checkout("o-1", "m_1", 2_000, "USD", "tok_visa"));
        w.clock.advance(PaymentParticipant.ABANDONED_AFTER);
        assertEquals(1, s.sweep());
        assertEquals(OrderStatus.CANCELLED, s.orders().order("o-1").status());
        assertEquals(1, s.orders().stock("sku-1"));
        assertEquals(0, w.pspA.calls() + w.pspB.calls());
    }

    @Test
    void bugApprovingAReviewAgainAfterACrashChargedASecondProvider() {
        CheckoutWorld w = faulty();
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_risky");
        faults.dieAfterTheCallTo = "psp_a";
        assertThrows(FaultyPsp.ProcessDied.class, () -> w.system.approveReview("o-1"));
        w.pspA.script(Scripted.UNAVAILABLE); // a second charge call would now go to psp_b
        w.system.approveReview("o-1");
        assertEquals(1, w.pspA.successfulCharges() + w.pspB.successfulCharges());
        w.clock.advance(PaymentParticipant.ABANDONED_AFTER);
        w.system.sweep();
        assertEquals(OrderStatus.CONFIRMED, w.system.orders().order("o-1").status());
        assertEquals(1, posted(w, "o-1", "CAPTURE"));
    }

    @Test
    void bugConnectionThatBrokeAfterTheChargeLeftThePaymentHalfway() {
        CheckoutWorld w = faulty();
        faults.breakAfterTheCall = true;
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        assertEquals(OrderStatus.CONFIRMED, w.system.orders().order("o-1").status(), "a status query found it");
        assertEquals(1, w.pspA.successfulCharges());
        assertEquals(0, w.pspB.calls());
    }

    @Test
    void bugRefundThatFailedOnceWasNeverTriedAgain() {
        CheckoutWorld w = faulty();
        w.pspA.script(Scripted.SLOW);
        w.pspA.scriptStatus(false, false, false);
        w.system.checkout("o-1", "m_1", 2_000, "USD", "tok_visa");
        w.system.expire(Duration.ofSeconds(5));
        faults.refundsRefused = 7; // down for longer than the bus would redeliver
        w.system.sweep();
        assertEquals("REFUNDING", payment(w, "o-1").status().name());
        assertEquals(0, posted(w, "o-1", "REFUND"));
        for (int i = 0; i < 6; i++) {
            w.system.sweep();
        }
        assertEquals(1, w.system.sweep(), "the refund API is back");
        assertEquals(OrderStatus.CANCELLED_REFUNDED, w.system.orders().order("o-1").status());
        assertEquals(1, posted(w, "o-1", "REFUND"));
        assertEquals(1, w.pspA.settlementReport().stream()
                .filter(l -> l.type() == SettlementLine.Type.REFUND).count());
        assertTrue(payment(w, "o-1").trail().size() < 10, "seven failures of one kind are one line");
        assertEquals(List.of("order_expired", "payment_refunded"),
                w.system.notifications().sentFor("o-1").stream().map(Email::template).toList());
    }

    @Test
    void bugOnePaymentTheSweeperCouldNotFinishStoppedEveryOther() {
        CheckoutWorld w = faulty();
        for (String id : List.of("o-1", "o-2")) {
            w.pspA.script(Scripted.SLOW);
            w.pspA.scriptStatus(false, false, false);
            w.system.checkout(id, "m_1", 2_000, "USD", "tok_visa");
        }
        faults.statusErrors = 1;
        assertEquals(1, w.system.sweep());
        assertEquals(OrderStatus.CONFIRMED, w.system.orders().order("o-2").status());
        assertEquals(1, w.system.sweep());
        assertEquals(OrderStatus.CONFIRMED, w.system.orders().order("o-1").status());
    }

    @Test
    void bugBackgroundJobStoppedForGoodAtItsFirstException() throws Exception {
        List<String> log = new CopyOnWriteArrayList<>();
        CountDownLatch runs = new CountDownLatch(3);
        ScheduledExecutorService background = Executors.newSingleThreadScheduledExecutor();
        try {
            background.scheduleAtFixedRate(PaymentApplication.guarded("sweep", () -> {
                runs.countDown();
                if (runs.getCount() == 1) {
                    throw new StackOverflowError("an Error stops the job just as well");
                }
                throw new IllegalStateException("one bad run");
            }, log::add), 0, 1, TimeUnit.MILLISECONDS);
            assertTrue(runs.await(30, TimeUnit.SECONDS), "runs again after a failure");
        } finally {
            background.shutdownNow();
        }
        assertTrue(log.get(0).contains("\"job\":\"sweep\"") && log.get(0).contains("one bad run"), log.get(0));
    }

    @Test
    void bugMessageWhoseHandlerFailedOnceWasSkippedAsACopyAndLost() {
        CheckoutWorld w = new CheckoutWorld();
        w.system.bus().publish(new Message("x-1", "PaymentCaptured", "no-such-order", Map.of("psp", "psp_a")));
        assertEquals(5, w.system.bus().deliverAll());
        assertEquals(1, w.system.bus().deadLetters().size());
    }

    @Test
    void bugLateAnswersOfOldCallsClosedTheBreakerBeforeATrialHadAnswered() {
        CheckoutWorld w = new CheckoutWorld();
        CircuitBreaker breaker = w.router.breaker("psp_a");
        PspAttempt ok = new PspAttempt(PspAttempt.Kind.ANSWERED, new ProviderCharge("ch", "k",
                ChargeStatus.SUCCEEDED, 1, "USD", null, w.clock.instant()), 0);
        PspAttempt refused = new PspAttempt(PspAttempt.Kind.UNAVAILABLE, null, 0);
        List<RoutingAttempt> calls = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            RoutingAttempt a = w.router.begin(new ChargeRequest("pay_" + i, 2_000, "USD", "tok_visa"));
            assertEquals(new RoutingAttempt.Call(w.pspA), a.start(w.clock.instant()));
            calls.add(a);
        }
        calls.subList(0, 10).forEach(a -> a.onCall(w.clock.instant(), refused));
        assertEquals(CircuitBreaker.State.OPEN, breaker.state());
        w.clock.advance(Duration.ofSeconds(30)); // psp_a may be tried again, and its score has healed
        RoutingAttempt trial = w.router.begin(new ChargeRequest("pay_trial", 2_000, "USD", "tok_visa"));
        assertEquals(new RoutingAttempt.Call(w.pspA), trial.start(w.clock.instant()));
        calls.subList(10, 13).forEach(a -> a.onCall(w.clock.instant(), ok));
        assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.state(), "three late answers are no trial calls");
        calls.get(13).onCall(w.clock.instant(), refused);
        assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.state(), "nor does a late failure open it again");
        trial.onCall(w.clock.instant(), refused);
        assertEquals(CircuitBreaker.State.OPEN, breaker.state());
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
