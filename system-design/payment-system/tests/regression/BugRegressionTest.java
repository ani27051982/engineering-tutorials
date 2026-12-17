package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.idempotency.IdempotencyKeyReusedException;
import com.tutorials.payments.idempotency.RequestInProgressException;
import com.tutorials.payments.ledger.AccountType;
import com.tutorials.payments.ledger.Entry;
import com.tutorials.payments.ledger.Ledger;
import com.tutorials.payments.ledger.UnbalancedTransactionException;
import com.tutorials.payments.payment.IllegalPaymentTransitionException;
import com.tutorials.payments.payment.PaymentRequest;
import com.tutorials.payments.payment.PaymentStatus;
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
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
    void anUnexpectedProviderErrorReleasesTheKey() {
        // Bug: the claim stayed IN_PROGRESS forever and every retry got 409.
        AtomicBoolean failOnce = new AtomicBoolean(true);
        World w = new World(real -> new Gate(real, null, null) {
            @Override
            public ProviderCharge charge(ChargeRequest r) {
                if (failOnce.getAndSet(false)) {
                    throw new IllegalStateException("bug in the client library");
                }
                return super.charge(r);
            }
        });
        assertThrows(IllegalStateException.class, () -> w.service.createPayment("k", World.request(2000)));
        assertFalse(w.service.createPayment("k", World.request(2000)).replayed());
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
