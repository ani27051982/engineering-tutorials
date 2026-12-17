package regression;

import com.tutorials.payments.checkout.NotificationService.Email;
import com.tutorials.payments.checkout.OrderService;
import com.tutorials.payments.checkout.PaymentParticipant;
import com.tutorials.payments.loadtest.CheckoutSimulation;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.reconciliation.BreakReport;
import com.tutorials.payments.reconciliation.SettlementFeed;
import com.tutorials.payments.reconciliation.StreamingReconciler;
import com.tutorials.payments.routing.PspProfile;
import com.tutorials.payments.routing.PspRouter;
import com.tutorials.payments.routing.RoutedCharge;
import com.tutorials.payments.routing.SimulatedPsp;
import com.tutorials.payments.routing.SimulatedPsp.Scripted;
import com.tutorials.payments.sharding.ShardMap;
import com.tutorials.payments.sharding.ShardedLedger;
import com.tutorials.payments.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Deterministic scenarios for the scale layer, written to golden files next to the five
 * original ones: sharding, the checkout saga, provider routing, reconciliation at scale
 * and the load-test simulation. Every clock is manual or virtual and every random stream
 * is seeded, so the files are the same on every machine.
 *
 * @author Animesh Kumar Dubey
 */
final class AdvancedGoldenScenarios {

    private AdvancedGoldenScenarios() {
    }

    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> s = new LinkedHashMap<>();
        s.put("sharding", AdvancedGoldenScenarios::sharding);
        s.put("saga", AdvancedGoldenScenarios::saga);
        s.put("psp_routing", AdvancedGoldenScenarios::pspRouting);
        s.put("reconciliation_at_scale", AdvancedGoldenScenarios::reconciliationAtScale);
        s.put("load_test", AdvancedGoldenScenarios::loadTest);
        return s;
    }

    // ------------------------------------------------------------------ sharding

    static Object sharding() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> accounts = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) {
            accounts.add(Accounts.merchantPayable("m_" + i, "USD"));
        }
        ShardMap four = ShardMap.of(4);
        Map<String, Object> growth = new LinkedHashMap<>();
        growth.put("slots", ShardMap.SLOTS);
        growth.put("slotsPerShardAt4", list(four.slotsPerShard()));
        growth.put("slotsPerShardAt5", list(four.rebalance(5).slotsPerShard()));
        growth.put("slotsMoved4to5", four.slotsMovedTo(four.rebalance(5)));
        growth.put("accounts", accounts.size());
        long movedBySlots = accounts.stream().filter(a -> four.shardOf(a) != four.rebalance(5).shardOf(a)).count();
        growth.put("accountsMovedBySlots4to5", movedBySlots);
        growth.put("accountsMovedByModulo4to5", ShardMap.movedByModulo(accounts, 4, 5));
        out.put("growth", growth);

        ManualClock clock = new ManualClock(Instant.parse("2026-11-27T12:00:00Z"));
        ShardedLedger ledger = new ShardedLedger(clock, 4);
        String hot = ledger.merchantAccount("m_hot", "USD");
        ledger.splitHotAccount(hot, 8);
        long expected = 0;
        for (int i = 0; i < 1_000; i++) {
            long amount = 1_000 + (i * 37L) % 4_000;
            long fee = amount * 290 / 10_000 + 30;
            ledger.capture("pay_" + i, "ch_" + i, "m_hot", "USD", amount, fee);
            expected += amount - fee;
        }
        for (int i = 0; i < 200; i++) {
            ledger.capture("pay_x" + i, "ch_x" + i, "m_" + i, "USD", 5_000, 175);
        }
        Map<String, Object> hotOut = new LinkedHashMap<>();
        hotOut.put("captures", 1_000);
        hotOut.put("subAccounts", 8);
        List<Object> subs = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String sub = ShardedLedger.subAccount(hot, i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("account", sub);
            row.put("shard", ledger.shardOf(sub));
            row.put("balanceMinor", ledger.balance(sub));
            subs.add(row);
        }
        hotOut.put("subAccountBalances", subs);
        hotOut.put("mainBeforeRollUp", ledger.balance(hot));
        hotOut.put("exactBeforeRollUp", ledger.exactBalance(hot));
        hotOut.put("expectedMinor", expected);
        hotOut.put("rolledUpMinor", ledger.rollUp(hot));
        hotOut.put("mainAfterRollUp", ledger.balance(hot));
        hotOut.put("postingsPerShard", list(ledger.postingsPerShard()));
        hotOut.put("imbalance", ledger.imbalance());
        hotOut.put("clearingAfter", ledger.clearingBalance("USD"));
        out.put("hotMerchant", hotOut);

        Map<String, Object> crash = new LinkedHashMap<>();
        String from = Accounts.merchantPayable("m_1", "USD");
        String to = null;
        for (int i = 2; to == null; i++) {
            String c = Accounts.merchantPayable("m_" + i, "USD");
            if (ledger.shardOf(c) != ledger.shardOf(from)) {
                to = c;
            }
        }
        ledger.crashBetweenLegs(id -> id.equals("mv-crash"));
        try {
            ledger.move("mv-crash", from, to, 1_000, "USD");
        } catch (ShardedLedger.SimulatedCrash expectedCrash) {
            crash.put("crashed", expectedCrash.getMessage());
        }
        crash.put("from", from + " (shard " + ledger.shardOf(from) + ")");
        crash.put("to", to + " (shard " + ledger.shardOf(to) + ")");
        crash.put("clearingWhileInFlight", ledger.clearingBalance("USD"));
        crash.put("imbalanceWhileInFlight", ledger.imbalance());
        crash.put("recovered", ledger.completeInFlightMoves());
        crash.put("clearingAfterRecovery", ledger.clearingBalance("USD"));
        out.put("crashBetweenLegs", crash);

        Map<String, Object> grow = new LinkedHashMap<>();
        grow.put("accountsCarried4to5", ledger.rebalance(5));
        grow.put("postingsPerShard", list(ledger.postingsPerShard()));
        grow.put("imbalance", ledger.imbalance());
        grow.put("hotExact", ledger.exactBalance(hot));
        out.put("rebalance", grow);
        return out;
    }

    // ------------------------------------------------------------------ saga

    static Object saga() {
        CheckoutWorld w = new CheckoutWorld();
        w.system.orders().setStock("sku-1", 100);
        w.system.relay().crashAfterPublish(m -> m.type().equals("PaymentCaptured"));
        w.system.bus().duplicateEvery(3);
        List<Object> steps = new ArrayList<>();
        step(steps, w, "o-1", "happy path", s -> s.checkout("o-1", "m_1", 2_000, "USD", "tok_visa"));
        step(steps, w, "o-2", "card declined: stock released", s -> {
            w.pspA.script(Scripted.DECLINE);
            s.checkout("o-2", "m_1", 2_000, "USD", "tok_visa");
        });
        step(steps, w, "o-3", "risk score 75: held for review", s -> s.checkout("o-3", "m_1", 3_000, "USD",
                "tok_risky"));
        step(steps, w, "o-3", "review approved", s -> s.approveReview("o-3"));
        step(steps, w, "o-4", "risk service slow, 90.00: fallback reviews", s -> {
            w.riskService.scriptLatency(Duration.ofMillis(800));
            s.checkout("o-4", "m_1", 9_000, "USD", "tok_visa");
        });
        step(steps, w, "o-5", "risk service slow, 40.00: fallback approves", s -> {
            w.riskService.scriptLatency(Duration.ofMillis(800));
            s.checkout("o-5", "m_1", 4_000, "USD", "tok_visa");
        });
        step(steps, w, "o-6", "psp_a answer lost, status API down: unknown", s -> {
            w.pspA.script(Scripted.SLOW);
            w.pspA.scriptStatus(false, false, false);
            s.checkout("o-6", "m_1", 2_500, "USD", "tok_visa");
        });
        step(steps, w, "o-6", "order expired after 5 s: stock released", s -> s.expire(Duration.ofSeconds(5)));
        step(steps, w, "o-6", "sweeper: psp_a says charged, so refund", s -> s.sweep());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("steps", steps);
        out.put("stockLeft", w.system.orders().stock("sku-1"));
        out.put("ordersByStatus", stringKeys(w.system.orders().countByStatus()));
        out.put("emailsSent", w.system.notifications().sent().size());
        out.put("relayPublished", w.system.relay().published());
        out.put("relayRepublished", w.system.relay().republished());
        out.put("busDelivered", w.system.bus().delivered());
        out.put("duplicatesSkipped", w.system.databases().stream().mapToLong(d -> d.duplicatesSkipped()).sum());
        out.put("pspACharges", w.pspA.successfulCharges());
        out.put("pspBCharges", w.pspB.successfulCharges());
        out.put("merchantExactMinor", w.ledger.exactBalance(Accounts.merchantPayable("m_1", "USD")));
        out.put("ledgerImbalance", w.ledger.imbalance());
        return out;
    }

    private static void step(List<Object> steps, CheckoutWorld w, String orderId, String label,
                             Consumer<com.tutorials.payments.checkout.CheckoutSystem> action) {
        action.accept(w.system);
        OrderService.Order o = w.system.orders().order(orderId);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("step", label);
        row.put("order", orderId);
        row.put("orderStatus", o.status().name());
        row.put("orderHistory", o.history());
        w.system.payments().paymentForOrder(orderId).ifPresent(p -> {
            row.put("paymentStatus", p.status().name());
            row.put("psp", p.psp());
            row.put("risk", p.risk());
            row.put("trail", p.trail());
        });
        row.put("emails", w.system.notifications().sentFor(orderId).stream().map(Email::template).toList());
        row.put("clockMillis", Duration.between(Instant.parse("2026-11-27T12:00:00Z"), w.clock.instant()).toMillis());
        steps.add(row);
    }

    // ------------------------------------------------------------------ routing

    static Object pspRouting() {
        List<Object> cases = new ArrayList<>();
        routingCase(cases, "psp_a refuses (503): fail over at once", PspRouter.Policy.SAFE,
                (a, b) -> a.script(Scripted.UNAVAILABLE));
        routingCase(cases, "psp_a processes but the answer is lost: ask, do not retry", PspRouter.Policy.SAFE,
                (a, b) -> a.script(Scripted.SLOW));
        routingCase(cases, "psp_a never got the request: key closed, then fail over", PspRouter.Policy.SAFE,
                (a, b) -> a.script(Scripted.BLACKHOLE));
        routingCase(cases, "status API down too: unknown, pinned to psp_a", PspRouter.Policy.SAFE, (a, b) -> {
            a.script(Scripted.SLOW);
            a.scriptStatus(false, false, false);
        });
        routingCase(cases, "status API recovers on the third query", PspRouter.Policy.SAFE, (a, b) -> {
            a.script(Scripted.SLOW);
            a.scriptStatus(false, false, true);
        });
        routingCase(cases, "anti-pattern: blind retry after a timeout", PspRouter.Policy.BLIND_RETRY_ON_TIMEOUT,
                (a, b) -> a.script(Scripted.SLOW));
        routingCase(cases, "both refuse", PspRouter.Policy.SAFE, (a, b) -> {
            a.script(Scripted.UNAVAILABLE);
            b.script(Scripted.UNAVAILABLE);
        });

        // A breaker in action: psp_a down for 10 s, health ranking off so only the breaker acts.
        ManualClock clock = new ManualClock(Instant.parse("2026-11-27T12:00:00Z"));
        SimulatedPsp a = new SimulatedPsp("psp_a", 180, 20, Duration.ofSeconds(5), PspProfile.perfect(), 1);
        SimulatedPsp b = new SimulatedPsp("psp_b", 220, 20, Duration.ofSeconds(5), PspProfile.perfect(), 2);
        a.degrade(clock.instant(), clock.instant().plusSeconds(10), new PspProfile(0, 1.0, 0, 0, 1_000, 0, 0));
        PspRouter r = new PspRouter(List.of(a, b), new PspRouter.Settings(0.0, 0.1, Duration.ofMillis(500), 3,
                Duration.ofSeconds(2), true, PspRouter.Policy.SAFE));
        List<Object> timeline = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            RoutedCharge c = r.charge(new ChargeRequest("pay_" + i, 10_000, "USD", "tok_visa"), clock,
                    clock::advance);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("t", Duration.between(Instant.parse("2026-11-27T12:00:00Z"), clock.instant()).toMillis());
            row.put("psp", c.psp());
            row.put("attempts", c.attempts());
            row.put("breakerA", r.breaker("psp_a").state().name());
            timeline.add(row);
            clock.advance(Duration.ofMillis(500));
        }
        Map<String, Object> breaker = new LinkedHashMap<>();
        breaker.put("callsToPspA", a.calls());
        breaker.put("transitions", r.breaker("psp_a").transitions().stream().map(t ->
                Duration.between(Instant.parse("2026-11-27T12:00:00Z"), t.at()).toMillis() + " ms: " + t.from()
                        + " -> " + t.to() + " (" + t.reason() + ")").toList());
        breaker.put("timeline", timeline);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cases", cases);
        out.put("breaker", breaker);
        return out;
    }

    private static void routingCase(List<Object> cases, String label, PspRouter.Policy policy,
                                    java.util.function.BiConsumer<SimulatedPsp, SimulatedPsp> setup) {
        ManualClock clock = new ManualClock(Instant.parse("2026-11-27T12:00:00Z"));
        SimulatedPsp a = new SimulatedPsp("psp_a", 180, 20, Duration.ofSeconds(5), PspProfile.perfect(), 1);
        SimulatedPsp b = new SimulatedPsp("psp_b", 220, 20, Duration.ofSeconds(5), PspProfile.perfect(), 2);
        setup.accept(a, b);
        PspRouter r = new PspRouter(List.of(a, b), PspRouter.Settings.standard().withPolicy(policy));
        RoutedCharge c = r.charge(new ChargeRequest("pay_1", 10_000, "USD", "tok_visa"), clock, clock::advance);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", label);
        row.put("status", c.status().name());
        row.put("psp", c.psp());
        row.put("attempts", c.attempts());
        row.put("statusQueries", c.statusQueries());
        row.put("trail", c.trail());
        row.put("elapsedMillis", Duration.between(Instant.parse("2026-11-27T12:00:00Z"), clock.instant()).toMillis());
        row.put("cardChargedAt", List.of(a, b).stream().filter(p -> p.chargeFor("pay_1")
                .filter(ch -> ch.status() == com.tutorials.payments.psp.ChargeStatus.SUCCEEDED).isPresent())
                .map(SimulatedPsp::name).toList());
        cases.add(row);
    }

    // ------------------------------------------------------------------ reconciliation

    static Object reconciliationAtScale() {
        SettlementFeed feed = SettlementFeed.standard(2026, 200_000);
        BreakReport r;
        try {
            r = StreamingReconciler.run(feed.ledger(), feed.report(), feed.cutoff(), 16, 4);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ourLines", r.ourLines());
        out.put("reportLines", r.reportLines());
        out.put("partitions", r.partitions());
        out.put("largestPartition", r.largestPartition());
        out.put("matched", r.matched());
        out.put("pending", r.pending());
        out.put("breaks", stringKeys(r.breaks()));
        out.put("totalBreaks", r.totalBreaks());
        out.put("breakMinor", stringKeys(r.breakMinor()));
        out.put("matchedMinor", r.matchedMinor());
        out.put("samples", stringKeys(r.samples()));
        out.put("report", List.of(r.text().split("\n")));
        return out;
    }

    // ------------------------------------------------------------------ load test

    private static List<CheckoutSimulation.Result> cachedLoad;

    /** @return the simulation results, computed once per JVM (it takes a few seconds) */
    static synchronized List<CheckoutSimulation.Result> loadResults() {
        if (cachedLoad == null) {
            cachedLoad = CheckoutSimulation.runAll();
        }
        return cachedLoad;
    }

    static Object loadTest() {
        CheckoutSimulation.Workload w = CheckoutSimulation.Workload.standard();
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> workload = new LinkedHashMap<>();
        workload.put("checkoutsPerSec", w.ratePerSec());
        workload.put("seconds", w.durationMs() / 1000);
        workload.put("merchants", w.merchants());
        workload.put("hotShare", w.hotShare());
        workload.put("pspADegradedFromSec", w.degradeFromMs() / 1000);
        workload.put("pspADegradedToSec", w.degradeToMs() / 1000);
        workload.put("riskSlowFromSec", w.riskSlowFromMs() / 1000);
        workload.put("riskSlowToSec", w.riskSlowToMs() / 1000);
        workload.put("riskBudgetMs", w.riskBudgetMs());
        workload.put("pspTimeoutMs", w.pspTimeoutMs());
        workload.put("shards", w.shards());
        workload.put("subAccounts", w.subAccounts());
        workload.put("rowHoldMicros", w.ledgerHoldMicros());
        out.put("workload", workload);
        List<Object> rows = new ArrayList<>();
        for (CheckoutSimulation.Result r : loadResults()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("config", r.config());
            row.put("checkouts", r.checkouts());
            row.put("authorizations", r.authorizations());
            row.put("authPerSec", round(r.authPerSec(), 1));
            row.put("successRate", round(r.successRate(), 4));
            row.put("declined", r.declined());
            row.put("failedNoProvider", r.failedNoProvider());
            row.put("unknownAfterRun", r.unknownAfterRun());
            row.put("resolvedBySweeper", r.resolvedBySweeper());
            row.put("statusQueries", r.statusQueries());
            row.put("riskFallbacks", r.riskFallbacks());
            row.put("riskReviews", r.riskReviews());
            row.put("p50Ms", round(r.p50Ms(), 1));
            row.put("p95Ms", round(r.p95Ms(), 1));
            row.put("p99Ms", round(r.p99Ms(), 1));
            row.put("doubleCharges", r.doubleCharges());
            row.put("ledgerImbalance", r.ledgerImbalance());
            row.put("hotBooksMatch", r.hotBooksMatch());
            row.put("hotLockWaitP99Ms", round(r.hotLockWaitP99Ms(), 1));
            row.put("hotLockMaxWaitMs", round(r.hotLockMaxWaitMs(), 1));
            row.put("pspAShare", round(r.pspAShare(), 4));
            row.put("breakerOpens", r.breakerOpens());
            row.put("pspFeesMinor", r.pspFeesMinor());
            rows.add(row);
        }
        out.put("results", rows);
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private static List<Integer> list(int[] a) {
        List<Integer> out = new ArrayList<>();
        for (int x : a) {
            out.add(x);
        }
        return out;
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }

    private static <K, V> Map<String, V> stringKeys(Map<K, V> m) {
        Map<String, V> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }
}
