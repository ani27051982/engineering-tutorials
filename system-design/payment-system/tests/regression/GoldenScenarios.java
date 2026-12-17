package regression;

import com.tutorials.payments.http.Views;
import com.tutorials.payments.idempotency.IdempotentResult;
import com.tutorials.payments.ledger.Entry;
import com.tutorials.payments.ledger.LedgerTransaction;
import com.tutorials.payments.ledger.UnbalancedTransactionException;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.payment.PaymentStatus;
import com.tutorials.payments.payment.PaymentView;
import com.tutorials.payments.payment.RetryPolicy;
import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.FakePaymentProvider;
import com.tutorials.payments.psp.FakePaymentProvider.Behavior;
import com.tutorials.payments.psp.PaymentProvider;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderRefund;
import com.tutorials.payments.reconciliation.ReconciliationReport;
import com.tutorials.payments.reconciliation.SettlementLine;
import com.tutorials.payments.webhook.WebhookOutcome;
import com.tutorials.payments.webhook.WebhookSigner;
import com.tutorials.payments.webhook.WebhookVerificationException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Deterministic scenarios behind the golden files in {@code tests/regression/golden/}.
 *
 * <p>{@link GoldenFileGenerator} writes each scenario's output to
 * {@code golden/<name>.json} ({@code make golden}); {@link GoldenFilesTest}
 * recomputes it and compares. Everything is deterministic: the clock is a
 * {@link com.tutorials.payments.support.ManualClock} that only moves when a timeout or a
 * back-off spends time, ids are sequential and nothing is random.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    private GoldenScenarios() {
    }

    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> s = new LinkedHashMap<>();
        s.put("idempotency", GoldenScenarios::idempotency);
        s.put("ledger", GoldenScenarios::ledger);
        s.put("payment_retries", GoldenScenarios::paymentRetries);
        s.put("reconciliation", GoldenScenarios::reconciliation);
        s.put("webhooks", GoldenScenarios::webhooks);
        // The scale layer: sharding, saga, routing, reconciliation at scale, load test.
        s.putAll(AdvancedGoldenScenarios.all());
        return s;
    }

    // ------------------------------------------------------------------ 1

    /** Example 1: the same request three times, a reused key, another merchant, refunds. */
    static Object idempotency() {
        World w = new World();
        List<Object> steps = new ArrayList<>();
        step(steps, w, "first POST, key order-1001", () -> w.service.createPayment("order-1001", World.request(2000)));
        step(steps, w, "client retries after losing the response", () ->
                w.service.createPayment("order-1001", World.request(2000)));
        step(steps, w, "double-clicked again", () -> w.service.createPayment("order-1001", World.request(2000)));
        step(steps, w, "same key, amount changed to 2500", () ->
                w.service.createPayment("order-1001", World.request(2500)));
        step(steps, w, "same key, another merchant", () -> w.service.createPayment("order-1001",
                new com.tutorials.payments.payment.PaymentRequest("m_bakery", 2000, "USD", "tok_visa")));
        step(steps, w, "refund 500, key refund-1", () -> w.service.refund("refund-1", "pay_1", 500));
        step(steps, w, "refund retried, key refund-1", () -> w.service.refund("refund-1", "pay_1", 500));
        step(steps, w, "refund 1600 exceeds the 1500 left", () -> w.service.refund("refund-2", "pay_1", 1600));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("steps", steps);
        out.put("providerCalls", w.psp.calls());
        out.put("chargesCreated", w.psp.chargesCreated());
        out.put("refundsInLedger", w.service.ledger().journal().stream().filter(t -> t.kind().equals("REFUND")).count());
        return out;
    }

    private static void step(List<Object> steps, World w, String label, Supplier<IdempotentResult<PaymentView>> call) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("step", label);
        try {
            IdempotentResult<PaymentView> r = call.get();
            m.put("result", "ok");
            m.put("replayed", r.replayed());
            m.put("paymentId", r.value().id());
            m.put("status", r.value().status().name());
            m.put("refundedMinor", r.value().refundedMinor());
        } catch (RuntimeException e) {
            m.put("result", e.getClass().getSimpleName());
            m.put("message", e.getMessage());
        }
        m.put("providerCallsSoFar", w.psp.calls());
        steps.add(m);
    }

    // ------------------------------------------------------------------ 2

    /** Example 2: capture, partial refund and settlement of one 20.00 payment, as journal entries. */
    static Object ledger() {
        World w = new World();
        w.service.createPayment("order-1", World.request(2000));
        w.service.refund("refund-1", "pay_1", 500);
        w.service.reconcile(w.clock.instant());
        Map<String, Object> out = new LinkedHashMap<>();
        List<Object> journal = new ArrayList<>();
        for (LedgerTransaction tx : w.service.ledger().journal()) {
            journal.add(Views.transaction(tx));
        }
        out.put("journal", journal);
        out.putAll(Views.balances(w.service.ledger()));
        out.put("ourFeeOn2000", com.tutorials.payments.payment.FeeSchedule.DEFAULT.feeFor(2000));
        out.put("providerFeeOn2000", FakePaymentProvider.fee(2000));
        String rejected;
        try {
            w.service.ledger().post("CAPTURE", "pay_x", null, List.of(
                    Entry.debit(Accounts.pspReceivable("USD"), 2000), Entry.credit(Accounts.merchantPayable("USD"), 1999)));
            rejected = "posted";
        } catch (UnbalancedTransactionException e) {
            rejected = e.getMessage();
        }
        out.put("unbalancedPostRejected", rejected);
        out.put("journalSizeAfterRejection", w.service.ledger().journal().size());
        return out;
    }

    // ------------------------------------------------------------------ 3

    /** Example 3: one payment per provider script, with every attempt and the time it took. */
    static Object paymentRetries() {
        List<Object> cases = new ArrayList<>();
        cases.add(retryCase("ok first time", Behavior.OK));
        cases.add(retryCase("503 then ok", Behavior.UNAVAILABLE, Behavior.OK));
        cases.add(retryCase("charged but answer lost, retry gets the same charge",
                Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.OK));
        cases.add(retryCase("declined: not retried", Behavior.DECLINE));
        cases.add(retryCase("503 three times: nothing charged, FAILED", Behavior.UNAVAILABLE, Behavior.UNAVAILABLE,
                Behavior.UNAVAILABLE));
        cases.add(retryCase("never reached the provider three times: UNKNOWN, lookup finds nothing",
                Behavior.TIMEOUT_BEFORE_PROCESSING, Behavior.TIMEOUT_BEFORE_PROCESSING,
                Behavior.TIMEOUT_BEFORE_PROCESSING));
        cases.add(retryCase("charged but every answer lost: UNKNOWN, lookup finds the charge",
                Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING));
        Map<String, Object> out = new LinkedHashMap<>();
        RetryPolicy r = RetryPolicy.DEFAULT;
        out.put("retryPolicy", Map.of("maxAttempts", r.maxAttempts(), "initialBackoffMillis", r.initial().toMillis(),
                "multiplier", r.multiplier(), "maxBackoffMillis", r.max().toMillis()));
        out.put("clientTimeoutMillis", World.CLIENT_TIMEOUT.toMillis());
        out.put("cases", cases);
        return out;
    }

    private static Object retryCase(String label, Behavior... script) {
        World w = new World();
        w.psp.script(script);
        PaymentView v = w.service.createPayment("order-1", World.request(2000)).value();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("case", label);
        m.put("script", Arrays.stream(script).map(Enum::name).toList());
        m.put("status", v.status().name());
        m.put("failureReason", v.failureReason());
        List<Object> attempts = new ArrayList<>();
        v.attempts().forEach(a -> attempts.add(List.of(a.number(),
                Duration.between(World.START, a.at()).toMillis(), a.outcome(), a.backoffMillis())));
        m.put("attempts [n, atMillis, outcome, backoffMillis]", attempts);
        m.put("elapsedMillis", w.elapsedMillis());
        if (v.status() == PaymentStatus.UNKNOWN) {
            m.put("afterResolve", w.service.resolve(v.id()).status().name());
        }
        m.put("chargesCreated", w.psp.chargesCreated());
        m.put("successfulCharges", w.psp.successfulCharges());
        m.put("ledgerTransactions", w.service.ledger().journal().size());
        return m;
    }

    // ------------------------------------------------------------------ 4

    /**
     * Example 4: a day with one of each discrepancy. The report drops ch_2 (missing), shows
     * 2950 for ch_3 (mismatched), and leaves ch_5 for tomorrow (pending); ch_4 is a charge
     * whose every answer was lost and never resolved (unexpected).
     */
    static Object reconciliation() {
        Set<String> dropped = Set.of("ch_2", "ch_5");
        World w = new World(real -> new TamperedReport(real, dropped, Map.of("ch_3", 2950L)));
        w.service.createPayment("order-1", World.request(2000));
        w.service.createPayment("order-2", World.request(1500));
        w.service.createPayment("order-3", World.request(3000));
        w.service.refund("refund-1", "pay_1", 400);
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING);
        w.service.createPayment("order-4", World.request(1200)); // UNKNOWN, never resolved
        var cutoff = w.clock.instant();
        w.clock.advance(Duration.ofHours(1));
        w.service.createPayment("order-5", World.request(800)); // after the cutoff
        ReconciliationReport first = w.service.reconcile(cutoff);
        int afterFirst = settlements(w);
        w.service.reconcile(cutoff);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cutoff", cutoff.toString());
        List<Object> report = new ArrayList<>();
        for (SettlementLine l : w.psp.settlementReport()) {
            if (!dropped.contains(l.externalId())) {
                report.add(List.of(l.externalId(), l.reference(), l.type().name(),
                        l.externalId().equals("ch_3") ? 2950L : l.grossMinor(), l.feeMinor()));
            }
        }
        out.put("providerReport [id, ref, type, gross, fee]", report);
        List<Object> ours = new ArrayList<>();
        for (LedgerTransaction tx : w.service.ledger().journal()) {
            if (tx.kind().equals("CAPTURE") || tx.kind().equals("REFUND")) {
                ours.add(List.of(tx.externalId(), tx.reference(), tx.kind(),
                        Math.abs(tx.netDebit(Accounts.pspReceivable(tx.currency()))), tx.postedAt().toString()));
            }
        }
        out.put("ourLedger [id, ref, kind, amount, postedAt]", ours);
        out.put("result", Views.reconciliation(first));
        out.put("settlementsBookedFirstRun", afterFirst);
        out.put("settlementsBookedAfterSecondRun", settlements(w));
        out.put("balancesAfter", Views.balances(w.service.ledger()));
        return out;
    }

    private static int settlements(World w) {
        return (int) w.service.ledger().journal().stream().filter(t -> t.kind().equals("SETTLEMENT")).count();
    }

    /** Delegates to the real fake, then edits its settlement report. */
    private record TamperedReport(PaymentProvider real, Set<String> drop, Map<String, Long> gross)
            implements PaymentProvider {
        @Override
        public ProviderCharge charge(ChargeRequest request) {
            return real.charge(request);
        }

        @Override
        public Optional<ProviderCharge> lookup(String idempotencyKey) {
            return real.lookup(idempotencyKey);
        }

        @Override
        public ProviderRefund refund(String idempotencyKey, String chargeId, long amountMinor) {
            return real.refund(idempotencyKey, chargeId, amountMinor);
        }

        @Override
        public List<SettlementLine> settlementReport() {
            List<SettlementLine> out = new ArrayList<>();
            for (SettlementLine l : real.settlementReport()) {
                if (drop.contains(l.externalId())) {
                    continue;
                }
                long g = gross.getOrDefault(l.externalId(), l.grossMinor());
                out.add(new SettlementLine(l.externalId(), l.reference(), l.type(), g, l.feeMinor(), l.currency()));
            }
            return out;
        }
    }

    // ------------------------------------------------------------------ 5

    /** Example 5: one row per delivery, in order, against one world. */
    static Object webhooks() {
        World w = new World();
        // pay_1: every answer lost, so UNKNOWN until a webhook says what happened.
        w.psp.script(Behavior.TIMEOUT_AFTER_PROCESSING, Behavior.TIMEOUT_AFTER_PROCESSING,
                Behavior.TIMEOUT_AFTER_PROCESSING);
        w.service.createPayment("order-1", World.request(2000));
        // pay_2: never reached the provider; resolved to FAILED; then the lost request is
        // processed after all (a provider bug or a replay), and a success webhook arrives.
        w.psp.script(Behavior.TIMEOUT_BEFORE_PROCESSING, Behavior.TIMEOUT_BEFORE_PROCESSING,
                Behavior.TIMEOUT_BEFORE_PROCESSING);
        w.service.createPayment("order-2", World.request(3000));
        w.service.resolve("pay_2");
        w.psp.charge(new ChargeRequest("pay_2", 3000, "USD", "tok_visa"));

        long now = w.clock.instant().getEpochSecond();
        WebhookSigner good = new WebhookSigner(World.SECRET);
        String[] e1 = w.psp.webhookFor("evt_1", "ch_1");
        String body = e1[0];
        List<Object> rows = new ArrayList<>();
        deliver(rows, w, "valid event for UNKNOWN pay_1", body, e1[1]);
        deliver(rows, w, "same event delivered again", body, e1[1]);
        String[] e2 = w.psp.webhookFor("evt_2", "ch_1");
        deliver(rows, w, "new event id, same outcome", e2[0], e2[1]);
        deliver(rows, w, "amount edited in transit", body.replace("2000", "200000"), e1[1]);
        deliver(rows, w, "signed with the wrong secret", body, new WebhookSigner("whsec_guess").header(body, now));
        deliver(rows, w, "timestamp 301 s old (replay)", body, good.header(body, now - 301));
        deliver(rows, w, "timestamp 300 s old (edge, accepted)", body, good.header(body, now - 300));
        deliver(rows, w, "timestamp 301 s in the future", body, good.header(body, now + 301));
        deliver(rows, w, "no v1 signature", body, "t=" + now);
        deliver(rows, w, "no header", body, null);
        String[] e3 = w.psp.webhookFor("evt_3", "ch_2");
        deliver(rows, w, "success for pay_2, which we recorded as FAILED", e3[0], e3[1]);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("toleranceSeconds", 300);
        out.put("signedPayloadOfEvt1", now + "." + body);
        out.put("headerOfEvt1", e1[1]);
        out.put("deliveries", rows);
        out.put("pay_1", w.service.payment("pay_1").status().name());
        out.put("pay_2", w.service.payment("pay_2").status().name());
        out.put("capturesInLedger", w.service.ledger().journal().stream().filter(t -> t.kind().equals("CAPTURE")).count());
        return out;
    }

    private static void deliver(List<Object> rows, World w, String label, String body, String header) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("delivery", label);
        try {
            WebhookOutcome o = w.service.handleWebhook(body, header);
            m.put("http", 200);
            m.put("outcome", o.name());
        } catch (WebhookVerificationException e) {
            m.put("http", 400);
            m.put("outcome", e.reason().name());
        }
        rows.add(m);
    }
}
