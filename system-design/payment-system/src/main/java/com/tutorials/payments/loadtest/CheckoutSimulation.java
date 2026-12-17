package com.tutorials.payments.loadtest;

import com.tutorials.payments.metrics.LatencyHistogram;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ChargeStatus;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderUnavailableException;
import com.tutorials.payments.risk.RiskDecision;
import com.tutorials.payments.risk.RiskGate;
import com.tutorials.payments.risk.RiskRequest;
import com.tutorials.payments.risk.SimulatedRiskService;
import com.tutorials.payments.routing.PspAttempt;
import com.tutorials.payments.routing.PspProfile;
import com.tutorials.payments.routing.PspRouter;
import com.tutorials.payments.routing.RoutedCharge;
import com.tutorials.payments.routing.RoutingAttempt;
import com.tutorials.payments.routing.SimulatedPsp;
import com.tutorials.payments.sharding.ShardedLedger;
import com.tutorials.payments.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.SplittableRandom;

/**
 * A deterministic discrete-event simulation of peak checkout traffic on a virtual clock,
 * driving the real {@link RiskGate}, {@link PspRouter} (with its {@link RoutingAttempt}s and
 * circuit breakers), {@link SimulatedPsp}s and {@link ShardedLedger}.
 *
 * <p>Checkouts arrive as a Poisson process. Each one is risk-checked within the gate's
 * budget, routed (calls, timeouts, status queries happen at their own virtual times, so
 * thousands of payments are in flight at once and the breakers see outcomes in time order),
 * and, when charged, captured on the ledger. A capture holds the row lock of the merchant
 * account it credits for {@code ledgerHoldMicros}; captures to one account queue behind each
 * other. One merchant ({@code m_hot}) receives {@code hotShare} of all checkouts.
 *
 * <p>Provider {@code psp_a} (cheaper) degrades in the middle of the run; the risk service is
 * slow for a few seconds. After the run, a sweeper asks the providers about every payment
 * still UNKNOWN (they have recovered by then). Then the books are checked: double charges
 * (one payment charged at two providers) and the ledger's imbalance must both be 0.
 *
 * @author Animesh Kumar Dubey
 */
public final class CheckoutSimulation {

    /** The hot merchant. */
    public static final String HOT = "m_hot";

    /**
     * The modelled workload.
     *
     * @param ratePerSec         checkouts per second
     * @param durationMs         simulated time
     * @param merchants          other merchants (uniform)
     * @param hotShare           share of checkouts for the hot merchant
     * @param medianAmountMinor  median amount (log-normal, sigma 0.8)
     * @param pspTimeoutMs       caller's timeout per provider call
     * @param degradeFromMs      psp_a degradation starts
     * @param degradeToMs        and ends
     * @param riskSlowFromMs     risk service slow from
     * @param riskSlowToMs       to
     * @param riskBudgetMs       the gate's budget
     * @param fallbackAllowMinor fallback approves up to this
     * @param ledgerHoldMicros   row-lock time of one capture
     * @param shards             ledger shards
     * @param subAccounts        the hot merchant's sub-accounts (when the config uses them)
     * @param rollUpEveryMs      roll-up period
     * @param seed               arrival seed
     */
    public record Workload(double ratePerSec, long durationMs, int merchants, double hotShare,
                           long medianAmountMinor, long pspTimeoutMs, long degradeFromMs, long degradeToMs,
                           long riskSlowFromMs, long riskSlowToMs, long riskBudgetMs, long fallbackAllowMinor,
                           long ledgerHoldMicros, int shards, int subAccounts, long rollUpEveryMs, long seed) {

        /** @return the standard peak: 2,000 checkouts/s for 20 s, half of them for one merchant */
        public static Workload standard() {
            return new Workload(2_000, 20_000, 2_000, 0.5, 4_000, 5_000, 5_000, 13_000, 8_000, 11_000, 150, 5_000,
                    1_200, 8, 16, 1_000, 2026);
        }

        /** @return psp_a's profile while degraded: 30% refusals, 5% lost, 10% slow, 1.5 s median */
        public PspProfile degraded() {
            return new PspProfile(0.03, 0.30, 0.05, 0.10, 1_500_000, 0.7, 0.30);
        }
    }

    /**
     * One configuration.
     *
     * @param name        label
     * @param twoPsps     false routes everything to psp_a
     * @param breakers    circuit breakers on
     * @param policy      timeout policy
     * @param subAccounts split the hot merchant
     */
    public record Config(String name, boolean twoPsps, boolean breakers, PspRouter.Policy policy,
                         boolean subAccounts) {
    }

    /**
     * Results of one configuration.
     *
     * @param config               label
     * @param checkouts            arrivals
     * @param authorizations       payments charged (including those resolved by the sweeper)
     * @param authPerSec           authorizations per simulated second
     * @param successRate          authorizations / checkouts the risk gate approved
     * @param declined             card declines
     * @param failedNoProvider     nothing charged: every provider refused or was open
     * @param unknownAfterRun      UNKNOWN when traffic stopped (status API down)
     * @param resolvedBySweeper    of those, charged according to the sweeper's status query
     * @param statusQueries        status queries made during the run
     * @param riskFallbacks        checks decided by the fallback rule
     * @param riskReviews          held for review
     * @param p50Ms                checkout latency, arrival to capture (or to the final answer)
     * @param p95Ms                95th percentile
     * @param p99Ms                99th percentile
     * @param doubleCharges        payments charged at two providers (must be 0)
     * @param ledgerImbalance      debits minus credits after the run (must be 0)
     * @param hotBooksMatch        the hot merchant's exact balance equals its captures minus fees
     * @param hotLockWaitP99Ms     p99 wait for the hot merchant's row lock
     * @param hotLockMaxWaitMs     longest such wait
     * @param pspAShare            share of authorizations charged at psp_a
     * @param breakerOpens         times psp_a's breaker opened
     * @param pspFeesMinor         provider fees on authorizations (cost)
     */
    public record Result(String config, long checkouts, long authorizations, double authPerSec, double successRate,
                         long declined, long failedNoProvider, long unknownAfterRun, long resolvedBySweeper,
                         long statusQueries, long riskFallbacks, long riskReviews, double p50Ms, double p95Ms,
                         double p99Ms, long doubleCharges, long ledgerImbalance, boolean hotBooksMatch,
                         double hotLockWaitP99Ms, double hotLockMaxWaitMs, double pspAShare, long breakerOpens,
                         long pspFeesMinor) {
    }

    private record Ev(long t, long seq, Runnable run) {
    }

    private static final Instant T0 = Instant.parse("2026-11-27T12:00:00Z");

    private final Workload w;
    private final Config cfg;
    private final PriorityQueue<Ev> events = new PriorityQueue<>((a, b) -> a.t != b.t ? Long.compare(a.t, b.t)
            : Long.compare(a.seq, b.seq));
    private long seq;
    private long now;
    private final SimulatedPsp pspA;
    private final SimulatedPsp pspB;
    private final PspRouter router;
    private final RiskGate risk;
    private final ShardedLedger ledger;
    private final String hotAccount;
    private final Map<String, Long> lockFreeAt = new HashMap<>();
    private final LatencyHistogram latency;
    private final LatencyHistogram hotWait;
    private final Map<String, String> unknown = new java.util.LinkedHashMap<>();
    private final Map<String, long[]> amounts = new HashMap<>();
    private long checkouts;
    private long approved;
    private long authorizations;
    private long declined;
    private long failed;
    private long reviews;
    private long statusQueries;
    private long hotExpected;
    private long pspFees;
    private long chargedAtA;

    private CheckoutSimulation(Workload w, Config cfg) {
        this.w = w;
        this.cfg = cfg;
        Duration timeout = Duration.ofMillis(w.pspTimeoutMs());
        pspA = new SimulatedPsp("psp_a", 180, 20, timeout, PspProfile.healthy(250), 101)
                .degrade(at(w.degradeFromMs() * 1000), at(w.degradeToMs() * 1000), w.degraded());
        pspB = new SimulatedPsp("psp_b", 220, 20, timeout, PspProfile.healthy(300), 202);
        PspRouter.Settings s = PspRouter.Settings.standard().withBreakers(cfg.breakers()).withPolicy(cfg.policy());
        router = new PspRouter(cfg.twoPsps() ? List.of(pspA, pspB) : List.of(pspA), s);
        risk = new RiskGate(new SimulatedRiskService(Duration.ofMillis(30), 0.5, 303)
                .slowDuring(at(w.riskSlowFromMs() * 1000), at(w.riskSlowToMs() * 1000), Duration.ofMillis(400)),
                Duration.ofMillis(w.riskBudgetMs()), w.fallbackAllowMinor());
        ledger = new ShardedLedger(new ManualClock(T0), w.shards());
        hotAccount = ledger.merchantAccount(HOT, "USD");
        if (cfg.subAccounts()) {
            ledger.splitHotAccount(hotAccount, w.subAccounts());
        }
        int expected = (int) (w.ratePerSec() * w.durationMs() / 1000 * 1.2) + 1_000;
        latency = new LatencyHistogram(expected);
        hotWait = new LatencyHistogram(expected);
    }

    private static Instant at(long micros) {
        return T0.plusNanos(micros * 1000);
    }

    private void schedule(long t, Runnable r) {
        events.add(new Ev(t, seq++, r));
    }

    /** @return the four standard configurations */
    public static List<Config> standardConfigs() {
        return List.of(
                new Config("1 PSP, no breaker", false, false, PspRouter.Policy.SAFE, true),
                new Config("2 PSPs, health + breakers", true, true, PspRouter.Policy.SAFE, true),
                new Config("2 PSPs, no sub-accounts", true, true, PspRouter.Policy.SAFE, false),
                new Config("blind retry on timeout", true, true, PspRouter.Policy.BLIND_RETRY_ON_TIMEOUT, true));
    }

    /** @return every standard configuration on the standard workload */
    public static List<Result> runAll() {
        List<Result> out = new ArrayList<>();
        for (Config c : standardConfigs()) {
            out.add(run(Workload.standard(), c));
        }
        return out;
    }

    /**
     * Runs one configuration.
     *
     * @param w   workload
     * @param cfg configuration
     * @return the results
     */
    public static Result run(Workload w, Config cfg) {
        return new CheckoutSimulation(w, cfg).execute();
    }

    private Result execute() {
        SplittableRandom r = new SplittableRandom(w.seed());
        long end = w.durationMs() * 1000;
        double t = 0;
        while (true) {
            t += -StrictMath.log(1 - r.nextDouble()) / w.ratePerSec() * 1e6;
            if (t >= end) {
                break;
            }
            long arrival = (long) t;
            String merchant = r.nextDouble() < w.hotShare() ? HOT : "m_" + r.nextInt(w.merchants());
            double g = StrictMath.sqrt(-2 * StrictMath.log(Math.max(r.nextDouble(), 1e-12)))
                    * StrictMath.cos(2 * Math.PI * r.nextDouble());
            long amount = Math.min(500_000, Math.max(100, Math.round(w.medianAmountMinor() * StrictMath.exp(0.8 * g))));
            double c = r.nextDouble();
            String card = c < 0.002 ? "tok_fraud" : c < 0.007 ? "tok_risky" : "tok_visa";
            long id = ++checkouts;
            schedule(arrival, () -> arrive("pay_" + id, merchant, amount, card, arrival));
        }
        for (long ru = w.rollUpEveryMs() * 1000; ru <= end + w.rollUpEveryMs() * 1000; ru += w.rollUpEveryMs() * 1000) {
            schedule(ru, this::rollUp);
        }
        while (!events.isEmpty()) {
            Ev e = events.poll();
            now = e.t();
            e.run().run();
        }
        // After the run: the sweeper asks about every UNKNOWN payment (the providers have recovered).
        long resolved = 0;
        Instant later = at(now + 60_000_000L);
        for (Map.Entry<String, String> u : unknown.entrySet()) {
            try {
                Optional<ProviderCharge> c = router.statusOf(u.getValue(), u.getKey(), later);
                if (c.isPresent() && c.get().status() == ChargeStatus.SUCCEEDED) {
                    capture(u.getKey(), c.get(), u.getValue(), now, now, false, merchants.get(u.getKey()));
                    resolved++;
                }
            } catch (ProviderUnavailableException stillDown) {
                // left for the next sweep
            }
        }
        rollUp();
        long doubles = 0;
        for (String key : amounts.keySet()) {
            int charged = 0;
            for (SimulatedPsp p : List.of(pspA, pspB)) {
                Optional<ProviderCharge> c = p.chargeFor(key);
                if (c.isPresent() && c.get().status() == ChargeStatus.SUCCEEDED) {
                    charged++;
                }
            }
            if (charged > 1) {
                doubles++;
            }
        }
        double seconds = w.durationMs() / 1000.0;
        return new Result(cfg.name(), checkouts, authorizations, round(authorizations / seconds, 1),
                round(approved == 0 ? 0 : (double) authorizations / approved, 4), declined, failed,
                unknown.size(), resolved, statusQueries, risk.fallbacks(), reviews,
                round(latency.percentileMicros(0.50) / 1000.0, 2), round(latency.percentileMicros(0.95) / 1000.0, 2),
                round(latency.percentileMicros(0.99) / 1000.0, 2), doubles, ledger.imbalance(),
                ledger.exactBalance(hotAccount) == hotExpected,
                round(hotWait.percentileMicros(0.99) / 1000.0, 2), round(maxWait / 1000.0, 2),
                round(authorizations == 0 ? 0 : (double) chargedAtA / authorizations, 4),
                router.breaker("psp_a").opens(), pspFees);
    }

    private long maxWait;

    private static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }

    private void arrive(String key, String merchant, long amount, String card, long arrival) {
        amounts.put(key, new long[] {amount});
        RiskGate.Outcome o = risk.check(new RiskRequest(key, merchant, amount, "USD", card), at(now));
        long after = now + o.waitedMicros();
        schedule(after, () -> {
            if (o.decision() == RiskDecision.DECLINE) {
                latency.record(now - arrival);
                return;
            }
            if (o.decision() == RiskDecision.REVIEW) {
                reviews++;
                latency.record(now - arrival);
                return;
            }
            approved++;
            ChargeRequest req = new ChargeRequest(key, amount, "USD", card);
            RoutingAttempt attempt = router.begin(req);
            step(attempt, attempt.start(at(now)), merchant, arrival);
        });
    }

    private void step(RoutingAttempt attempt, RoutingAttempt.Action a, String merchant, long arrival) {
        switch (a) {
            case RoutingAttempt.Call c -> {
                PspAttempt res = c.psp().attempt(attempt.request(), at(now));
                schedule(now + res.latencyMicros(), () -> step(attempt, attempt.onCall(at(now), res), merchant,
                        arrival));
            }
            case RoutingAttempt.Query q -> schedule(now + q.after().toNanos() / 1000, () -> {
                statusQueries++;
                step(attempt, PspRouter.query(attempt, q.psp(), attempt.request().idempotencyKey(), at(now)),
                        merchant, arrival);
            });
            case RoutingAttempt.Done d -> finish(attempt.request().idempotencyKey(), d.result(), merchant, arrival);
        }
    }

    private void finish(String key, RoutedCharge rc, String merchant, long arrival) {
        switch (rc.status()) {
            case SUCCEEDED -> capture(key, rc.charge(), rc.psp(), arrival, now, true, merchant);
            case DECLINED -> {
                declined++;
                latency.record(now - arrival);
            }
            case FAILED -> {
                failed++;
                latency.record(now - arrival);
            }
            case UNKNOWN -> {
                unknown.put(key, rc.psp());
                merchants.put(key, merchant);
                latency.record(now - arrival);
            }
        }
    }

    private final Map<String, String> merchants = new HashMap<>();

    /** Takes the credited account's row lock, posts the real capture, records the latency. */
    private void capture(String key, ProviderCharge charge, String psp, long arrival, long at, boolean record,
                         String merchant) {
        long amount = charge.amountMinor();
        long fee = FeeSchedule.DEFAULT.feeFor(amount);
        ShardedLedger.Posting posting = ledger.capture(key, charge.chargeId(), merchant, "USD", amount, fee);
        String credited = posting.tx().entries().get(1).account();
        long start = Math.max(at, lockFreeAt.getOrDefault(credited, 0L));
        lockFreeAt.put(credited, start + w.ledgerHoldMicros());
        long done = start + w.ledgerHoldMicros();
        if (merchant.equals(HOT)) {
            hotExpected += amount - fee;
            hotWait.record(start - at);
            maxWait = Math.max(maxWait, start - at);
        }
        authorizations++;
        pspFees += (psp.equals("psp_a") ? pspA : pspB).feeFor(amount);
        if (psp.equals("psp_a")) {
            chargedAtA++;
        }
        if (record) {
            latency.record(done - arrival);
        }
    }

    private void rollUp() {
        if (!cfg.subAccounts()) {
            return;
        }
        long moved = ledger.rollUp(hotAccount);
        if (moved != 0) {
            // The roll-up holds the main account's row for one capture's time per sub-account.
            long start = Math.max(now, lockFreeAt.getOrDefault(hotAccount, 0L));
            lockFreeAt.put(hotAccount, start + w.ledgerHoldMicros() * w.subAccounts());
        }
    }

    /** @return {@link Accounts#merchantPayable(String, String)} of the hot merchant in USD */
    public static String hotAccountName() {
        return Accounts.merchantPayable(HOT, "USD");
    }
}
