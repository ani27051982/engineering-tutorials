package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.ledger.Ledger;
import com.tutorials.payments.payment.PaymentStatus;
import com.tutorials.payments.psp.FakePaymentProvider;
import com.tutorials.payments.psp.FakePaymentProvider.Behavior;
import com.tutorials.payments.reconciliation.ReconciliationReport;
import com.tutorials.payments.webhook.WebhookOutcome;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * All five examples working together through {@link
 * com.tutorials.payments.PaymentService}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class PaymentFlowTest {

    @Test
    void payRefundInFullAndSettleWithEveryBalanceAccountedFor() {
        World w = new World();
        w.service.createPayment("order-1", World.request(2000));
        w.service.refund("refund-1", "pay_1", 2000);
        ReconciliationReport report = w.service.reconcile(w.clock.instant());
        assertTrue(report.clean());
        assertEquals(List.of("ch_1", "re_1"), report.matched());
        Ledger l = w.service.ledger();
        assertEquals(PaymentStatus.REFUNDED, w.service.payment("pay_1").status());
        assertEquals(0, l.balance("psp_receivable:USD"));
        // We keep our 88 fee on a full refund, so the merchant owes it: a negative liability.
        assertEquals(-88, l.balance("merchant_payable:USD"));
        assertEquals(88, l.balance("fee_revenue:USD"));
        assertEquals(1940 - 2000, l.balance("cash:USD"));
        assertEquals(60, l.balance("psp_fees:USD"));
        long[] trial = l.trialBalance();
        assertEquals(trial[0], trial[1]);
    }

    @Test
    void anUnknownPaymentIsSettledByTheProvidersWebhook() {
        World w = new World();
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING);
        assertEquals(PaymentStatus.UNKNOWN, w.service.createPayment("k", World.request(4200)).value().status());
        assertEquals(0, w.service.ledger().journal().size());
        String[] hook = w.psp.webhookFor("evt_1", "ch_1");
        assertEquals(WebhookOutcome.APPLIED, w.service.handleWebhook(hook[0], hook[1]));
        assertEquals(PaymentStatus.SUCCEEDED, w.service.payment("pay_1").status());
        assertEquals(4200, w.service.ledger().balance("psp_receivable:USD"));
        assertEquals(PaymentStatus.SUCCEEDED, w.service.resolve("pay_1").status()); // no-op now
        assertEquals(1, w.service.ledger().journal().size());
    }

    @Test
    void theRetriesSpendExactlyTheirBackOffAndTimeoutsOnTheClock() {
        World w = new World();
        w.psp.script(Behavior.UNAVAILABLE, Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.OK);
        var v = w.service.createPayment("k", World.request(2000)).value();
        assertEquals(PaymentStatus.SUCCEEDED, v.status());
        // 503 (0 ms) + 200 back-off + 10 s timeout + 400 back-off.
        assertEquals(10_600, w.elapsedMillis());
        assertEquals(List.of("unavailable", "timeout", "succeeded"),
                v.attempts().stream().map(a -> a.outcome()).toList());
    }

    @Test
    void historyRecordsEveryStateWithItsReason() {
        World w = new World();
        w.psp.script(Behavior.TIMEOUT_BEFORE_PROCESSING, Behavior.TIMEOUT_BEFORE_PROCESSING,
                Behavior.TIMEOUT_BEFORE_PROCESSING);
        w.service.createPayment("k", World.request(2000));
        w.service.resolve("pay_1");
        assertEquals(List.of(PaymentStatus.CREATED, PaymentStatus.PROCESSING, PaymentStatus.UNKNOWN,
                PaymentStatus.FAILED), w.service.payment("pay_1").history().stream().map(t -> t.status()).toList());
    }

    @Test
    void manyClientsRetryingConcurrentlyChargeEachOrderExactlyOnce() throws Exception {
        World w = new World();
        int orders = 40;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < orders; i++) {
                String key = "order-" + i;
                long amount = 1000 + i;
                for (int copy = 0; copy < 3; copy++) {
                    futures.add(pool.submit(() -> {
                        try {
                            w.service.createPayment(key, World.request(amount));
                        } catch (com.tutorials.payments.idempotency.RequestInProgressException busy) {
                            // A real client backs off and retries; the first copy is charging.
                        }
                    }));
                }
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(orders, w.psp.chargesCreated());
        assertEquals(orders, w.service.payments().size());
        long expected = 0;
        for (int i = 0; i < orders; i++) {
            expected += 1000 + i;
        }
        assertEquals(expected, w.service.ledger().balance("psp_receivable:USD"));
        long[] trial = w.service.ledger().trialBalance();
        assertEquals(trial[0], trial[1]);
    }

    @Test
    void settlementMovesMoneyFromReceivableToCashMinusProviderFees() {
        World w = new World();
        w.service.createPayment("a", World.request(2000));
        w.service.createPayment("b", World.request(10_000));
        w.service.reconcile(w.clock.instant());
        Ledger l = w.service.ledger();
        long fees = FakePaymentProvider.fee(2000) + FakePaymentProvider.fee(10_000);
        assertEquals(12_000 - fees, l.balance("cash:USD"));
        assertEquals(fees, l.balance("psp_fees:USD"));
        assertEquals(0, l.balance("psp_receivable:USD"));
        // What we owe merchants is untouched by settlement: 12,000 minus our fees (88 + 320).
        assertEquals(12_000 - 88 - 320, l.balance("merchant_payable:USD"));
    }
}
