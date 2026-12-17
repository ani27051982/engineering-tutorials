package com.tutorials.payments.http;

import com.tutorials.payments.checkout.CheckoutSystem;
import com.tutorials.payments.checkout.NotificationService;
import com.tutorials.payments.checkout.OrderService;
import com.tutorials.payments.checkout.PaymentParticipant;
import com.tutorials.payments.ledger.Entry;
import com.tutorials.payments.ledger.Ledger;
import com.tutorials.payments.ledger.LedgerTransaction;
import com.tutorials.payments.payment.ChargeAttempt;
import com.tutorials.payments.payment.PaymentView;
import com.tutorials.payments.reconciliation.Discrepancy;
import com.tutorials.payments.reconciliation.ReconciliationReport;
import com.tutorials.payments.routing.PspRouter;
import com.tutorials.payments.routing.RoutedPsp;
import com.tutorials.payments.sharding.ShardedLedger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns domain objects into JSON-ready maps with a fixed key order, shared by the HTTP API
 * and the golden files so both show the same shape.
 *
 * @author Animesh Kumar Dubey
 */
public final class Views {

    private Views() {
    }

    /**
     * @param p a payment snapshot
     * @return its JSON shape
     */
    public static Map<String, Object> payment(PaymentView p) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", p.id());
        out.put("merchantId", p.merchantId());
        out.put("amountMinor", p.amountMinor());
        out.put("currency", p.currency());
        out.put("status", p.status().name());
        out.put("providerChargeId", p.providerChargeId());
        out.put("failureReason", p.failureReason());
        out.put("refundedMinor", p.refundedMinor());
        List<Object> attempts = new ArrayList<>();
        for (ChargeAttempt a : p.attempts()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("attempt", a.number());
            m.put("at", a.at().toString());
            m.put("outcome", a.outcome());
            m.put("backoffMillis", a.backoffMillis());
            attempts.add(m);
        }
        out.put("attempts", attempts);
        return out;
    }

    /**
     * @param tx a ledger transaction
     * @return its JSON shape
     */
    public static Map<String, Object> transaction(LedgerTransaction tx) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", tx.id());
        out.put("kind", tx.kind());
        out.put("reference", tx.reference());
        out.put("externalId", tx.externalId());
        out.put("currency", tx.currency());
        out.put("postedAt", tx.postedAt().toString());
        List<Object> entries = new ArrayList<>();
        for (Entry e : tx.entries()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("account", e.account());
            m.put("direction", e.direction().name());
            m.put("amountMinor", e.amountMinor());
            entries.add(m);
        }
        out.put("entries", entries);
        return out;
    }

    /**
     * @param ledger the ledger
     * @return balances by account plus the trial balance
     */
    public static Map<String, Object> balances(Ledger ledger) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("balances", new LinkedHashMap<>(ledger.balances()));
        long[] trial = ledger.trialBalance();
        out.put("totalDebits", trial[0]);
        out.put("totalCredits", trial[1]);
        out.put("balanced", trial[0] == trial[1]);
        return out;
    }

    /**
     * @param r a reconciliation report
     * @return its JSON shape
     */
    public static Map<String, Object> reconciliation(ReconciliationReport r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clean", r.clean());
        out.put("matched", r.matched());
        out.put("pending", r.pending());
        List<Object> problems = new ArrayList<>();
        for (Discrepancy d : r.discrepancies()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", d.kind().name());
            m.put("externalId", d.externalId());
            m.put("reference", d.reference());
            m.put("ledgerMinor", d.ledgerMinor());
            m.put("providerMinor", d.providerMinor());
            m.put("note", d.note());
            problems.add(m);
        }
        out.put("discrepancies", problems);
        return out;
    }

    /**
     * @param system the checkout system
     * @param orderId an order
     * @return the order, its payment and the emails sent for it
     */
    public static Map<String, Object> checkout(CheckoutSystem system, String orderId) {
        OrderService.Order o = system.orders().order(orderId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", o.orderId());
        out.put("merchantId", o.merchantId());
        out.put("amountMinor", o.amountMinor());
        out.put("currency", o.currency());
        out.put("status", o.status().name());
        out.put("history", o.history());
        Map<String, Object> pay = null;
        var payment = system.payments().paymentForOrder(orderId);
        if (payment.isPresent()) {
            PaymentParticipant.Payment p = payment.get();
            pay = new LinkedHashMap<>();
            pay.put("paymentId", p.paymentId());
            pay.put("status", p.status().name());
            pay.put("psp", p.psp());
            pay.put("chargeId", p.chargeId());
            pay.put("risk", p.risk());
            pay.put("trail", p.trail());
        }
        out.put("payment", pay);
        List<Object> emails = new ArrayList<>();
        for (NotificationService.Email e : system.notifications().sentFor(orderId)) {
            emails.add(e.template());
        }
        out.put("notifications", emails);
        return out;
    }

    /**
     * @param ledger the sharded ledger
     * @return per-shard postings and trial balances, and the global check
     */
    public static Map<String, Object> shards(ShardedLedger ledger) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("shards", ledger.shardSummary());
        long[] tb = ledger.trialBalance();
        out.put("totalDebits", tb[0]);
        out.put("totalCredits", tb[1]);
        out.put("imbalance", tb[0] - tb[1]);
        out.put("clearingInFlight", ledger.clearingBalance("USD"));
        out.put("inFlightMoves", ledger.inFlightMoves().size());
        out.put("balances", new LinkedHashMap<String, Object>(ledger.balances()));
        return out;
    }

    /**
     * @param router the provider router
     * @return each provider's breaker state, health and call counts
     */
    public static Map<String, Object> psps(PspRouter router) {
        List<Object> rows = new ArrayList<>();
        for (RoutedPsp p : router.providers()) {
            Map<String, Object> row = new LinkedHashMap<>();
            long[] o = router.outcomes(p.name());
            row.put("name", p.name());
            row.put("feeOn10000", p.feeFor(10_000));
            row.put("breaker", router.breaker(p.name()).state().name());
            row.put("health", Math.round(router.health(p.name()) * 1000) / 1000.0);
            row.put("answered", o[0]);
            row.put("failed", o[1]);
            rows.add(row);
        }
        return Map.of("psps", rows);
    }
}
