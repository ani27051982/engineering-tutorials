package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.PaymentService;
import com.tutorials.payments.idempotency.IdempotencyKeyReusedException;
import com.tutorials.payments.idempotency.RequestInProgressException;
import com.tutorials.payments.ledger.AccountType;
import com.tutorials.payments.ledger.Entry;
import com.tutorials.payments.ledger.Ledger;
import com.tutorials.payments.ledger.UnbalancedTransactionException;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.payment.IllegalPaymentTransitionException;
import com.tutorials.payments.payment.PaymentRequest;
import com.tutorials.payments.payment.PaymentStatus;
import com.tutorials.payments.payment.RetryPolicy;
import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.FakePaymentProvider.Behavior;
import com.tutorials.payments.psp.PaymentProvider;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderRefund;
import com.tutorials.payments.reconciliation.SettlementLine;
import com.tutorials.payments.support.ManualClock;
import com.tutorials.payments.webhook.WebhookOutcome;
import com.tutorials.payments.webhook.WebhookSigner;
import com.tutorials.payments.webhook.WebhookVerificationException;
import com.tutorials.payments.webhook.WebhookVerifier;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named bugs that real payment systems have shipped, each pinned by a test that fails if
 * the bug comes back.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private long captures(World w) {
        return w.service.ledger().journal().stream().filter(t -> t.kind().equals("CAPTURE")).count();
    }

    @Test
    void retryAfterATimeoutDoesNotChargeTheCardTwice() {
        // Bug: each retry sent a fresh provider idempotency key, so a lost answer meant two charges.
        World w = new World();
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.OK);
        assertEquals(PaymentStatus.SUCCEEDED, w.service.createPayment("k", World.request(2000)).value().status());
        assertEquals(2, w.psp.calls());
        assertEquals(1, w.psp.chargesCreated());
        assertEquals(1, captures(w));
    }

    @Test
    void aTimeoutIsRecordedAsUnknownNeverAsFailed() {
        // Bug: "timed out" was shown as "failed"; the customer paid again and was charged twice.
        World w = new World();
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING);
        assertEquals(PaymentStatus.UNKNOWN, w.service.createPayment("k", World.request(2000)).value().status());
        assertEquals(PaymentStatus.SUCCEEDED, w.service.resolve("pay_1").status());
    }

    @Test
    void aConcurrentDuplicateIsRefusedWhileTheFirstIsStillCharging() throws Exception {
        // Bug: check-then-insert on the key let two simultaneous requests both charge.
        CountDownLatch inProvider = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        World w = new World(real -> new Gate(real, inProvider, release));
        CompletableFuture<PaymentStatus> first = CompletableFuture.supplyAsync(
                () -> w.service.createPayment("k", World.request(2000)).value().status());
        assertTrue(inProvider.await(30, TimeUnit.SECONDS));
        assertThrows(RequestInProgressException.class, () -> w.service.createPayment("k", World.request(2000)));
        release.countDown();
        assertEquals(PaymentStatus.SUCCEEDED, first.get(30, TimeUnit.SECONDS));
        assertTrue(w.service.createPayment("k", World.request(2000)).replayed());
        assertEquals(1, w.psp.chargesCreated());
    }

    @Test
    void aKeyReusedWithADifferentAmountIsRefusedNotReplayed() {
        // Bug: the replay returned the 20.00 payment to a client that asked for 25.00.
        World w = new World();
        w.service.createPayment("k", World.request(2000));
        assertThrows(IdempotencyKeyReusedException.class, () -> w.service.createPayment("k", World.request(2500)));
        assertEquals(1, w.psp.calls());
    }

    @Test
    void twoMerchantsUsingTheSameKeyGetTwoPayments() {
        // Bug: a global key space replayed merchant A's payment to merchant B.
        World w = new World();
        w.service.createPayment("order-1", World.request(2000));
        var other = w.service.createPayment("order-1", new PaymentRequest("m_other", 2000, "USD", "tok_visa"));
        assertFalse(other.replayed());
        assertEquals("pay_2", other.value().id());
    }

    @Test
    void anUnexpectedErrorAfterTheChargeEndsUnknownAndNeverChargesTwice() {
        // Bug: a connection reset after the card was charged released the key; the retry with the
        // same key was a new payment with a new provider key, and the card was charged again.
        AtomicBoolean broken = new AtomicBoolean(true);
        World w = new World(real -> new Gate(real, null, null) {
            @Override
            public ProviderCharge charge(ChargeRequest r) {
                ProviderCharge charged = super.charge(r);
                if (broken.get()) {
                    throw new IllegalStateException("connection reset");
                }
                return charged;
            }
        });
        // The first call must answer, not throw, and must not leave the key in progress forever.
        assertEquals(PaymentStatus.UNKNOWN, w.service.createPayment("k", World.request(2000)).value().status());
        broken.set(false);
        var retry = w.service.createPayment("k", World.request(2000));
        assertTrue(retry.replayed());
        assertEquals("pay_1", retry.value().id());
        assertEquals(1, w.psp.successfulCharges());
        assertEquals(PaymentStatus.SUCCEEDED, w.service.resolve("pay_1").status());
        assertEquals(1, captures(w));
    }

    @Test
    void aWebhookThatSettlesThePaymentDuringTheRetriesStands() {
        // Bug: the last timeout tried SUCCEEDED -> UNKNOWN; the exception released the key and the
        // client's retry charged the card a second time.
        World[] self = new World[1];
        AtomicInteger calls = new AtomicInteger();
        World w = new World(real -> new Gate(real, null, null) {
            @Override
            public ProviderCharge charge(ChargeRequest r) {
                if (calls.incrementAndGet() == 3) { // the webhook of the first, lost answer comes in now
                    String[] e = self[0].psp.webhookFor("evt_1", "ch_1");
                    assertEquals(WebhookOutcome.APPLIED, self[0].service.handleWebhook(e[0], e[1]));
                }
                return super.charge(r);
            }
        });
        self[0] = w;
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING);
        var first = w.service.createPayment("k", World.request(2000));
        assertEquals(PaymentStatus.SUCCEEDED, first.value().status());
        assertNull(first.value().failureReason());
        assertTrue(w.service.createPayment("k", World.request(2000)).replayed());
        assertEquals(1, w.psp.successfulCharges());
        assertEquals(1, captures(w));
    }

    @Test
    void aSettledPaymentIsNotSentToTheProviderAgain() {
        // Bug: the retries went on although a webhook had settled the payment in the back-off.
        World[] self = new World[1];
        World w = new World(real -> new Gate(real, null, null) {
            @Override
            public ProviderCharge charge(ChargeRequest r) {
                try {
                    return super.charge(r);
                } finally {
                    String[] e = self[0].psp.webhookFor("evt_1", "ch_1");
                    self[0].service.handleWebhook(e[0], e[1]);
                }
            }
        });
        self[0] = w;
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING);
        assertEquals(PaymentStatus.SUCCEEDED, w.service.createPayment("k", World.request(2000)).value().status());
        assertEquals(1, w.psp.calls());
    }

    @Test
    void aRefundTheProviderRemembersLongerThanWeDoIsNotBookedTwice() {
        // Bug: after 24 h our store had forgotten the key, the provider returned the old refund, and
        // the ledger took the merchant's money a second time.
        World w = new World();
        w.service.createPayment("k", World.request(2000));
        w.service.refund("r1", "pay_1", 500);
        w.clock.advance(Duration.ofHours(24));
        assertEquals(500, w.service.refund("r1", "pay_1", 500).value().refundedMinor());
        assertEquals(1, w.service.ledger().journal().stream().filter(t -> t.kind().equals("REFUND")).count());
        w.clock.advance(Duration.ofHours(24));
        assertThrows(IdempotencyKeyReusedException.class, () -> w.service.refund("r1", "pay_1", 700));
        assertEquals(1500, w.service.ledger().balance("psp_receivable:USD"));
        assertTrue(w.service.reconcile(w.clock.instant()).clean());
    }

    /** One payment whose every answer was lost: UNKNOWN, charged once as ch_1. */
    private static World unknownPayment() {
        World w = new World();
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING);
        w.service.createPayment("k", World.request(2000));
        return w;
    }

    private static WebhookOutcome deliver(World w, String body) {
        return w.service.handleWebhook(body, new WebhookSigner(World.SECRET).header(body,
                w.clock.instant().getEpochSecond()));
    }

    @Test
    void aWebhookOfAnotherTypeIsIgnoredNotTakenForADecline() {
        // Bug: every type but charge.succeeded counted as a decline, so "charge.pending" failed a paid payment.
        World w = unknownPayment();
        String pending = w.psp.webhookFor("evt_1", "ch_1")[0].replace("charge.succeeded", "charge.pending");
        assertEquals("IGNORED", deliver(w, pending).name());
        assertEquals("IGNORED", deliver(w, "{\"id\":\"evt_2\",\"type\":\"payout.paid\"}").name());
        assertEquals(PaymentStatus.UNKNOWN, w.service.payment("pay_1").status());
        assertEquals(PaymentStatus.SUCCEEDED, w.service.resolve("pay_1").status());
    }

    @Test
    void aWebhookForAnotherAmountOrCurrencyIsAConflictAndNeverBooked() {
        // Bug: an event for 99.00 EUR on a 20.00 USD payment was booked as 99.00 EUR.
        World w = unknownPayment();
        String body = w.psp.webhookFor("evt_1", "ch_1")[0];
        assertEquals(WebhookOutcome.CONFLICT, deliver(w, body.replace("2000", "9900")));
        assertEquals(WebhookOutcome.CONFLICT, deliver(w, body.replace("evt_1", "evt_2").replace("USD", "EUR")));
        assertEquals(PaymentStatus.UNKNOWN, w.service.payment("pay_1").status());
        assertEquals(0, captures(w));
    }

    @Test
    void aWebhookThatCouldNotBeHandledIsHandledOnItsRedelivery() {
        // Bug: the event id was remembered before the effect, so the redelivery after an error was
        // answered DUPLICATE_EVENT and the outcome was lost.
        World w = new World();
        World other = unknownPayment();
        String body = other.psp.webhookFor("evt_1", "ch_1")[0];
        assertThrows(NoSuchElementException.class, () -> deliver(w, body));
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING);
        w.service.createPayment("k", World.request(2000));
        String noAmount = body.replace("\"amountMinor\":2000,", "");
        assertThrows(IllegalArgumentException.class, () -> deliver(w, noAmount));
        assertEquals(PaymentStatus.UNKNOWN, w.service.payment("pay_1").status());
        assertEquals(WebhookOutcome.APPLIED, deliver(w, body));
        assertEquals(1, captures(w));
    }

    @Test
    void aSettlementLineWithoutAFeeIsBookedAndNoLineIsLost() {
        // Bug: a fee of 0 made the posting fail after the line was marked settled: never booked, report clean.
        World w = new World(real -> new Gate(real, null, null) {
            @Override
            public List<SettlementLine> settlementReport() {
                return super.settlementReport().stream().map(l -> new SettlementLine(l.externalId(), l.reference(),
                        l.type(), l.grossMinor(), 0, l.currency())).toList();
            }
        });
        w.service.createPayment("k", World.request(2000));
        w.service.reconcile(w.clock.instant());
        assertEquals(2000, w.service.ledger().balance("cash:USD"));
        assertEquals(0, w.service.ledger().balance("psp_receivable:USD"));
    }

    @Test
    void aSettlementLineWithAnUnusualFeeIsBookedAndHoldsUpNoOther() {
        // A fee above the amount, and a negative one (a rebate): the ledger takes positive amounts only,
        // so the sign must become the side, or this line stops every reconciliation from now on.
        long[] fees = {2_500, -100, 60};
        World w = new World(real -> new Gate(real, null, null) {
            @Override
            public List<SettlementLine> settlementReport() {
                List<SettlementLine> lines = super.settlementReport();
                return IntStream.range(0, lines.size()).mapToObj(i -> new SettlementLine(lines.get(i).externalId(),
                        lines.get(i).reference(), lines.get(i).type(), lines.get(i).grossMinor(), fees[i],
                        lines.get(i).currency())).toList();
            }
        });
        for (int i = 0; i < fees.length; i++) {
            w.service.createPayment("k" + i, World.request(2000));
        }
        assertTrue(w.service.reconcile(w.clock.instant()).clean());
        assertEquals(0, w.service.ledger().balance("psp_receivable:USD"));
        assertEquals(2_460, w.service.ledger().balance("psp_fees:USD"));
        assertEquals(6_000 - 2_460, w.service.ledger().balance("cash:USD"));
    }

    @Test
    void aPaymentThatCouldBeChargedButNotBookedIsRefusedBeforeTheProviderIsCalled() {
        // Bug: with a fixed fee above the amount the card was charged and the ledger refused the capture.
        World w = new World();
        PaymentService dear = new PaymentService(w.clock, w.psp, w.clock::advance, RetryPolicy.DEFAULT,
                new FeeSchedule(290, 100), new WebhookVerifier(List.of(World.SECRET), w.clock,
                WebhookVerifier.DEFAULT_TOLERANCE));
        assertThrows(IllegalArgumentException.class, () -> dear.createPayment("k", World.request(100)));
        assertEquals(0, w.psp.calls());
        PaymentService free = new PaymentService(w.clock, w.psp, w.clock::advance, RetryPolicy.DEFAULT,
                new FeeSchedule(0, 0), new WebhookVerifier(List.of(World.SECRET), w.clock,
                WebhookVerifier.DEFAULT_TOLERANCE));
        assertEquals(PaymentStatus.SUCCEEDED, free.createPayment("k", World.request(100)).value().status());
        assertEquals(100, free.ledger().balance("merchant_payable:USD"));
    }

    @Test
    void aReplayedWebhookDoesNotPostTheCaptureTwice() {
        // Bug: the handler trusted delivery to be exactly once; a redelivery doubled the balance.
        World w = new World();
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING);
        w.service.createPayment("k", World.request(2000));
        String[] e = w.psp.webhookFor("evt_1", "ch_1");
        assertEquals(WebhookOutcome.APPLIED, w.service.handleWebhook(e[0], e[1]));
        assertEquals(WebhookOutcome.DUPLICATE_EVENT, w.service.handleWebhook(e[0], e[1]));
        String[] again = w.psp.webhookFor("evt_2", "ch_1");
        assertEquals(WebhookOutcome.ALREADY_KNOWN, w.service.handleWebhook(again[0], again[1]));
        w.service.resolve("pay_1");
        assertEquals(1, captures(w));
    }

    @Test
    void theWebhookSignatureIsCheckedOnTheRawBytes() {
        // Bug: the handler parsed and re-serialised JSON before verifying; any provider-side
        // whitespace change broke every webhook, and the "fix" was to skip verification.
        World w = new World();
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING);
        w.service.createPayment("k", World.request(2000));
        String spaced = w.psp.webhookFor("evt_1", "ch_1")[0].replace(",", ", ");
        long now = w.clock.instant().getEpochSecond();
        assertEquals(WebhookOutcome.APPLIED,
                w.service.handleWebhook(spaced, new WebhookSigner(World.SECRET).header(spaced, now)));
        String compact = spaced.replace(", ", ",");
        assertThrows(WebhookVerificationException.class,
                () -> w.service.handleWebhook(compact, new WebhookSigner(World.SECRET).header(spaced, now)));
    }

    @Test
    void aFailedPaymentIsNeverFlippedToSucceededByAWebhook() {
        // Bug: a late "succeeded" webhook overwrote FAILED, after the customer had been told to pay again.
        World w = new World();
        w.psp.script(Behavior.TIMEOUT_BEFORE_PROCESSING, Behavior.TIMEOUT_BEFORE_PROCESSING,
                Behavior.TIMEOUT_BEFORE_PROCESSING);
        w.service.createPayment("k", World.request(2000));
        assertEquals(PaymentStatus.FAILED, w.service.resolve("pay_1").status());
        w.psp.charge(new ChargeRequest("pay_1", 2000, "USD", "tok_visa"));
        String[] e = w.psp.webhookFor("evt_1", "ch_1");
        assertEquals(WebhookOutcome.CONFLICT, w.service.handleWebhook(e[0], e[1]));
        assertEquals(PaymentStatus.FAILED, w.service.payment("pay_1").status());
        assertEquals(0, captures(w));
    }

    @Test
    void refundsCannotExceedWhatIsLeftOrTouchAFailedPayment() {
        // Bug: two partial refunds were each checked against the original amount.
        World w = new World();
        w.service.createPayment("k", World.request(2000));
        w.service.refund("r1", "pay_1", 1500);
        assertThrows(IllegalArgumentException.class, () -> w.service.refund("r2", "pay_1", 600));
        assertEquals(PaymentStatus.REFUNDED, w.service.refund("r3", "pay_1", 500).value().status());
        w.psp.script(Behavior.DECLINE);
        w.service.createPayment("k2", World.request(2000));
        assertThrows(IllegalPaymentTransitionException.class, () -> w.service.refund("r4", "pay_2", 100));
    }

    @Test
    void settlementIsBookedOnceHoweverOftenReconciliationRuns() {
        // Bug: a nightly job re-run after a crash booked the same payout twice.
        World w = new World();
        w.service.createPayment("k", World.request(2000));
        Instant now = w.clock.instant();
        w.service.reconcile(now);
        w.service.reconcile(now);
        w.service.reconcile(now);
        assertEquals(1, w.service.ledger().journal().stream().filter(t -> t.kind().equals("SETTLEMENT")).count());
        assertEquals(0, w.service.ledger().balance("psp_receivable:USD"));
        assertEquals(1940, w.service.ledger().balance("cash:USD"));
    }

    @Test
    void aPostingWhoseSumsOverflowIsRejectedNotWrapped() {
        // Bug: unchecked long addition let huge debits wrap negative and "balance".
        Ledger ledger = new Ledger(new ManualClock(World.START));
        ledger.open("a", AccountType.ASSET, "USD");
        ledger.open("b", AccountType.LIABILITY, "USD");
        assertThrows(UnbalancedTransactionException.class, () -> ledger.post("X", "r", null, List.of(
                Entry.debit("a", Long.MAX_VALUE), Entry.debit("a", 2), Entry.credit("b", Long.MAX_VALUE),
                Entry.credit("b", 2))));
        assertEquals(0, ledger.journal().size());
    }

    /** Delegates to the real provider; optionally parks charge calls until released. */
    private static class Gate implements PaymentProvider {
        private final PaymentProvider real;
        private final CountDownLatch entered;
        private final CountDownLatch release;

        Gate(PaymentProvider real, CountDownLatch entered, CountDownLatch release) {
            this.real = real;
            this.entered = entered;
            this.release = release;
        }

        @Override
        public ProviderCharge charge(ChargeRequest request) {
            if (entered != null) {
                entered.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("never released");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            return real.charge(request);
        }

        @Override
        public Optional<ProviderCharge> lookup(String key) {
            return real.lookup(key);
        }

        @Override
        public ProviderRefund refund(String key, String chargeId, long amountMinor) {
            return real.refund(key, chargeId, amountMinor);
        }

        @Override
        public List<SettlementLine> settlementReport() {
            return real.settlementReport();
        }
    }
}
