package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.core.Breaker;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.Granularity;
import com.tutorials.degradation.core.RecsFallback;
import com.tutorials.degradation.engine.CallRunner;
import com.tutorials.degradation.engine.CheckoutService;
import com.tutorials.degradation.examples.Scenarios;
import com.tutorials.degradation.model.Dependency;
import com.tutorials.degradation.model.Page;
import com.tutorials.degradation.model.Source;
import com.tutorials.degradation.sim.ChaosSimulation;
import com.tutorials.degradation.sim.OversellSimulation;
import com.tutorials.degradation.sim.Workload;
import com.tutorials.degradation.sim.World;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * One test per bug this lesson shows (or that was found while building it). Each test
 * switches the bug on, shows the damage, and shows the fix holding.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static Map<String, Object> row(Map<String, Object> scenario, String name) {
        @SuppressWarnings("unchecked")
        Map<String, Object> rows = (Map<String, Object>) scenario.get("configurations");
        @SuppressWarnings("unchecked")
        Map<String, Object> r = (Map<String, Object>) rows.get(name);
        return r;
    }

    private static double num(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).doubleValue();
    }

    @Test
    void bugFallbackQueriedTheSameOverloadedDatabaseAndFailedEveryPage() {
        Map<String, Object> s = Scenarios.expensiveFallback();
        Map<String, Object> fix = row(s, "static top sellers (the fix)");
        Map<String, Object> bug = row(s, "database query, no budget (the bug)");
        assertEquals(100.0, num(fix, "successDuringOutagePct"));
        assertTrue(num(fix, "maxDbUtilisation") < 0.8);
        assertTrue(num(bug, "successDuringOutagePct") < 5, "the fallback took the database down with it");
        assertTrue(num(bug, "successAfterOutagePct") < 5, "and it did not come back when recommendations did");
        assertEquals(-1.0, num(bug, "recoveredAtS"));
    }

    private static double dbUnits(World w) {
        double total = 0;
        for (int s = 0; s < w.config().shards; s++) {
            total += w.backends().shardQueue("eu", s).admitted();
        }
        return total;
    }

    @Test
    void bugBrownoutSwitchedRecommendationsOffAndRanTheExpensiveFallbackOnEveryPage() {
        Config bug = Config.defaults();
        bug.recsFallback = RecsFallback.DB_TOP_SELLERS;
        World wb = World.eu(bug);
        wb.pages().controller("eu").override(1, wb.now()); // level 1 drops recommendations to save capacity
        double before = dbUnits(wb);
        wb.render("eu", "sku-1", 1);
        assertEquals(2.0 + bug.dbFallbackUnits, dbUnits(wb) - before, 1e-9,
                "dropping the widget still paid for its fallback query");

        World wf = World.eu(Config.defaults());
        wf.pages().controller("eu").override(1, wf.now());
        before = dbUnits(wf);
        Page p = wf.render("eu", "sku-1", 1);
        assertEquals(2.0, dbUnits(wf) - before, 1e-9, "only the catalogue and inventory reads");
        assertEquals(Source.STATIC, p.components().get(Dependency.RECOMMENDATIONS).source());
    }

    @SuppressWarnings("unchecked")
    private static long shownPrice(Page p) {
        return ((Number) ((Map<String, Object>) p.components().get(Dependency.PRICE).value()).get("amountMinor"))
                .longValue();
    }

    @Test
    void bugCheckoutWithoutRevalidationChargedTheStalePrice() {
        for (boolean revalidate : new boolean[] {false, true}) {
            Config cfg = Config.defaults();
            cfg.revalidateAtCheckout = revalidate;
            World w = World.eu(cfg);
            w.backends().setPrice("sku-42", 1999);
            w.render("eu", "sku-42", 1);
            w.fault(Fault.errors("eu", Dependency.PRICE, 10, 200, 1.0));
            w.advanceTo(60_000_000L);
            w.backends().setPrice("sku-42", 2499);
            Page p = w.render("eu", "sku-42", 120);
            assertEquals(Source.STALE, p.components().get(Dependency.PRICE).source());
            assertEquals(1999, shownPrice(p));
            w.advanceTo(130_000_000L);
            CheckoutService.Outcome o = w.checkout().checkout("eu", "sku-42", 1, 1999, w.now());
            if (revalidate) {
                assertEquals(CheckoutService.Result.PRICE_UNAVAILABLE, o.result(), "no charge on an unknown price");
                w.advanceTo(210_000_000L);
                o = w.checkout().checkout("eu", "sku-42", 1, 1999, w.now());
                assertEquals(CheckoutService.Result.PRICE_CHANGED, o.result());
                assertEquals(2499, o.livePriceMinor());
            } else {
                assertEquals(CheckoutService.Result.CHARGED, o.result());
                assertEquals(1999, o.chargedMinor(), "charged the stale price: 500 lost on every order");
            }
        }
    }

    @Test
    void bugInventoryCacheShowedInStockAndOversoldWithoutCheckoutRecheck() {
        OversellSimulation.Result bug = OversellSimulation.run(40, 10, 0.1, 120, 30, 1, false, 7);
        OversellSimulation.Result fix = OversellSimulation.run(40, 10, 0.1, 120, 30, 1, true, 7);
        OversellSimulation.Result threshold = OversellSimulation.run(40, 10, 0.1, 120, 30, 25, false, 7);
        assertTrue(bug.oversold() > 10, "oversold " + bug.oversold());
        assertEquals(0, fix.oversold());
        assertEquals(40, fix.sold());
        assertEquals(bug.oversold(), fix.refused(), "the re-check turns every oversell into a refusal");
        assertEquals(0, threshold.oversold(), "a threshold above the sales per refresh hides the gap");
    }

    @Test
    void bugBrownoutWithoutHysteresisFlappedBetweenLevels() {
        Map<String, Object> s = Scenarios.brownoutHysteresis();
        Map<String, Object> naive = row(s, "naive controller");
        Map<String, Object> design = row(s, "hysteresis (the design)");
        assertTrue(num(naive, "levelChanges") >= 20, "naive changes " + naive.get("levelChanges"));
        assertTrue(num(design, "levelChanges") <= 4, "design changes " + design.get("levelChanges"));
        assertTrue(num(design, "failed") < num(naive, "failed"));
        assertTrue(num(design, "revenuePct") > num(row(s, "no brownout"), "revenuePct"));
    }

    private static Page budgetPage(Config cfg, World[] out) {
        cfg.brownout = false;
        World w = World.eu(cfg);
        w.render("eu", "sku-1", 0.5);
        w.fault(Fault.slow("eu", Dependency.REVIEWS, -1, 5, 100, 100));
        w.fault(Fault.hang("eu", Dependency.RECOMMENDATIONS, 5, 100));
        out[0] = w;
        return w.render("eu", "sku-1", 10_000_000L, 0);
    }

    @Test
    void bugSequentialCallsBlewThePageBudget() {
        World[] w = new World[1];
        Page parallel = budgetPage(Config.defaults(), w);
        Config seq = Config.defaults();
        seq.parallelCalls = false;
        Page sequential = budgetPage(seq, w);
        assertTrue(parallel.latencyMicros() < 110_000, "parallel " + parallel.latencyMicros());
        assertTrue(sequential.latencyMicros() > 190_000, "sequential " + sequential.latencyMicros());
        for (Dependency d : List.of(Dependency.PERSONALISATION, Dependency.ADS, Dependency.SHIPPING)) {
            assertEquals(Source.LIVE, parallel.components().get(d).source(), d.label());
            assertTrue(sequential.components().get(d).source() != Source.LIVE,
                    d.label() + " was healthy but never got a turn");
        }
    }

    @Test
    void bugNoPerCallTimeoutWaitedForTheSlowestDependency() {
        World[] w = new World[1];
        Page withTimeouts = budgetPage(Config.defaults(), w);
        Config none = Config.defaults();
        none.perCallTimeouts = false;
        Page without = budgetPage(none, w);
        assertTrue(without.latencyMicros() > 190_000, "a hung call held the page to the deadline");
        assertTrue(withTimeouts.latencyMicros() < 110_000);
        CallRunner.Outcome recs = w[0].lastCalls().stream()
                .filter(o -> o.call().dependency() == Dependency.RECOMMENDATIONS).findFirst().orElseThrow();
        assertEquals(CallRunner.Kind.TIMEOUT, recs.kind());
    }

    private static long[] shardRun(Granularity g) {
        Config cfg = Config.defaults();
        cfg.breakerGranularity = g;
        Workload w = Workload.standard().with(Map.of("ap", 400.0), 20);
        long[] calls = new long[1];
        ChaosSimulation.Result r = ChaosSimulation.run(g.name(), cfg, w,
                List.of(Fault.slow("ap", Dependency.CATALOGUE, 2, 5, 15, 150)), null,
                (req, shard, o, start) -> {
                    if (shard == 2 && o.call().dependency() == Dependency.CATALOGUE && o.kind() != CallRunner.Kind.OK) {
                        calls[0]++;
                    }
                });
        return new long[] {calls[0], r.breakerOpens()};
    }

    @Test
    void bugGlobalBreakerMissedABrokenShard() {
        long[] global = shardRun(Granularity.GLOBAL);
        long[] shard = shardRun(Granularity.SHARD);
        assertEquals(0, global[1], "one shard in four failing is a 25% failure rate: below the 50% trip point");
        assertTrue(shard[1] > 0);
        assertTrue(shard[0] * 2 < global[0], "timed-out calls to the sick shard: " + shard[0] + " vs " + global[0]);
    }

    @Test
    void bugFallbackRewroteTheCacheTimestampSoAStalePriceNeverExpired() {
        for (boolean bug : new boolean[] {false, true}) {
            Config cfg = Config.defaults();
            cfg.refreshCacheOnFallback = bug;
            World w = World.eu(cfg);
            w.render("eu", "sku-42", 1);
            w.fault(Fault.errors("eu", Dependency.PRICE, 10, 100_000, 1.0));
            Page last = null;
            for (int s = 240; s <= 1_500; s += 240) {
                last = w.render("eu", "sku-42", s);
            }
            Source src = last.components().get(Dependency.PRICE).source();
            if (bug) {
                assertEquals(Source.STALE, src, "a 25-minute-old price still served as if 4 minutes old");
                assertTrue(last.buyable());
            } else {
                assertEquals(Source.MISSING, src, "past the 10-minute bound: no price, no buy box");
                assertFalse(last.buyable());
            }
        }
    }

    @Test
    void bugHalfOpenProbeWasLeakedWhenThePageRanOutOfBudget() {
        // The bug, on a bare breaker: every probe is taken by a page that then has no time to call.
        Config cfg = Config.defaults();
        Breaker leaky = new Breaker("x", cfg, null);
        for (int i = 0; i < cfg.breakerMinCalls; i++) {
            assertTrue(leaky.allow(i * 1_000L));
            leaky.record(i * 1_000L, false);
        }
        long later = cfg.breakerOpenMicros + 1_000_000L;
        for (int i = 0; i < cfg.breakerProbes; i++) {
            assertTrue(leaky.allow(later));
        }
        assertFalse(leaky.allow(later + 3_600_000_000L), "an hour later it still waits for probes never sent");

        // The fix, through the page service: a page without budget gives its probe back.
        World w = World.eu(cfg);
        w.pages().controller("eu").override(0, 0); // keep the brownout out of it
        w.fault(Fault.errors("eu", Dependency.ADS, 0, 6, 1.0));
        for (int i = 0; i < cfg.breakerMinCalls; i++) {
            w.render("eu", "sku-1", 1 + i * 0.2);
        }
        Breaker ads = w.pages().breakers().get("ads@eu");
        assertEquals(Breaker.State.OPEN, ads.state());
        for (int i = 0; i < cfg.breakerProbes; i++) {
            Page late = w.render("eu", "sku-1", 12_000_000L + i * 10_000L, cfg.budgetMicros - 2_000); // queued 198 ms
            assertEquals("no_budget", late.components().get(Dependency.ADS).reason());
        }
        assertEquals(Breaker.State.HALF_OPEN, ads.state());
        for (int i = 0; i < cfg.breakerProbes; i++) {
            assertEquals(Source.LIVE, w.render("eu", "sku-1", 13 + i).components().get(Dependency.ADS).source());
        }
        assertEquals(Breaker.State.CLOSED, ads.state());
    }
}
