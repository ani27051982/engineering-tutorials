package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.DependencySpec;
import com.tutorials.degradation.engine.CallRunner;
import com.tutorials.degradation.engine.CheckoutService;
import com.tutorials.degradation.engine.PageRequest;
import com.tutorials.degradation.engine.RealCalls;
import com.tutorials.degradation.engine.VirtualCalls;
import com.tutorials.degradation.model.Dependency;
import com.tutorials.degradation.model.Page;
import com.tutorials.degradation.model.PageStatus;
import com.tutorials.degradation.model.Source;
import com.tutorials.degradation.sim.World;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Rendering one page on a virtual clock: parallel calls under one deadline, the fallback
 * for each dependency, the partial response, revenue weighting, and checkout.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PageServiceTest {

    @Test
    void aHealthyPageIsFullAndCallsEveryDependencyInParallel() {
        World w = World.eu(Config.defaults());
        Page p = w.render("eu", "sku-1", 1);
        assertEquals(PageStatus.FULL, p.status());
        assertEquals(1.0, p.revenueFraction(), 1e-9);
        assertEquals(List.of(), p.degradedParts());
        assertEquals(8, w.lastCalls().size());
        long slowest = w.lastCalls().stream().mapToLong(CallRunner.Outcome::endMicros).max().orElseThrow();
        assertEquals(slowest - 1_000_000L, p.latencyMicros(), 2_000, "the page takes as long as its slowest call");
    }

    @Test
    void theCatalogueIsTheOnlyDependencyThatCanFailThePage() {
        Config cfg = Config.defaults();
        cfg.staticSnapshot = false;
        World w = World.eu(cfg);
        w.fault(Fault.errors("eu", Dependency.CATALOGUE, 0, 100, 1.0));
        Page p = w.render("eu", "sku-9", 1);
        assertEquals(PageStatus.FAILED, p.status());
        assertEquals("catalogue_missing", p.failure());
        assertEquals(0.0, p.revenueFraction());
    }

    @Test
    void theStaticSnapshotKeepsAColdProductOnline() {
        World w = World.eu(Config.defaults());
        w.fault(Fault.errors("eu", Dependency.CATALOGUE, 0, 100, 1.0));
        Page p = w.render("eu", "sku-9", 1);
        assertEquals(PageStatus.DEGRADED, p.status());
        assertEquals(Source.STALE, p.components().get(Dependency.CATALOGUE).source());
        assertTrue(((Map<?, ?>) p.components().get(Dependency.CATALOGUE).value()).containsKey("fromStaticSnapshot"));
    }

    @Test
    void theSnapshotIsRebuiltEveryNightAndRunsOutOnlyWhenTheRebuildStops() {
        for (boolean rebuilt : new boolean[] {true, false}) {
            Config cfg = Config.defaults();
            if (!rebuilt) {
                cfg.snapshotRebuildMicros = Long.MAX_VALUE;
            }
            World w = World.eu(cfg);
            w.fault(Fault.errors("eu", Dependency.CATALOGUE, 0, 1e6, 1.0));
            assertEquals(PageStatus.DEGRADED, w.render("eu", "sku-9", 17 * 3_600).status());
            Page p = w.render("eu", "sku-9", 19 * 3_600); // 6 h old at the start, so 25 h without a rebuild
            assertEquals(rebuilt ? PageStatus.DEGRADED : PageStatus.FAILED, p.status());
            if (rebuilt) {
                assertEquals(3_600, p.maxStaleSeconds(), "an hour after the nightly job");
            }
        }
    }

    @Test
    void aSlowAnswerReadBeforeAPriceChangeDoesNotReplaceTheNewerOne() {
        World w = World.eu(Config.defaults());
        w.backends().setPrice("sku-3", 1000);
        w.fault(Fault.slow("eu", Dependency.PRICE, -1, 1, 1.005, 40)); // the first call only
        w.advanceTo(1_000_000L);
        VirtualPage slow = new VirtualPage(w, "sku-3", 1_000_000L);
        w.backends().setPrice("sku-3", 2000);
        VirtualPage fast = new VirtualPage(w, "sku-3", 1_010_000L);
        assertTrue(slow.priceArrived() > fast.priceArrived(), "the older answer arrives last");
        fast.apply();
        slow.apply();
        w.fault(Fault.errors("eu", Dependency.PRICE, 2, 100, 1.0));
        Page p = w.render("eu", "sku-3", 3);
        assertEquals(2000L, ((Map<?, ?>) p.components().get(Dependency.PRICE).value()).get("amountMinor"));
    }

    /** Renders a page now and holds back what its calls store, so a test can choose the order. */
    private static final class VirtualPage {
        private final List<Runnable> effects = new ArrayList<>();
        private long priceArrived;

        VirtualPage(World w, String sku, long at) {
            w.pages().observeCalls((req, shard, o, start) -> {
                if (o.call().dependency() == Dependency.PRICE) {
                    assertEquals(CallRunner.Kind.OK, o.kind());
                    priceArrived = o.endMicros();
                }
            });
            w.pages().render(new PageRequest("v", "eu", sku, "u"), at, at,
                    new VirtualCalls(w.backends(), w.config()), (t, r) -> effects.add(r));
            w.pages().observeCalls(null);
        }

        long priceArrived() {
            return priceArrived;
        }

        void apply() {
            effects.forEach(Runnable::run);
        }
    }

    @Test
    void onlyWhatAFallbackReadsIsCached() {
        World w = World.eu(Config.defaults());
        w.render("eu", "sku-1", 1);
        w.advanceTo(2_000_000L);
        for (Dependency d : Dependency.PAGE) {
            boolean read = List.of(Dependency.CATALOGUE, Dependency.PRICE, Dependency.INVENTORY, Dependency.REVIEWS)
                    .contains(d);
            assertEquals(read ? 1 : 0, w.pages().cache("eu", d).size(), d.label());
        }
    }

    @Test
    void waitingForAHungCallDoesNotExtendTheTimeoutOfTheNextOne() {
        Config cfg = Config.defaults();
        for (Dependency d : Dependency.PAGE) {
            cfg.specs.put(d, new DependencySpec(d == Dependency.SHIPPING ? 10_000 : 150_000, 100, 0.01, 0, 0, 0));
        }
        World w = World.eu(cfg);
        w.fault(Fault.hang("eu", Dependency.RECOMMENDATIONS, 0, 1e6));
        w.fault(Fault.slow("eu", Dependency.SHIPPING, -1, 0, 1e6, 40)); // answers after 40 ms, timeout 10 ms
        long t0 = System.nanoTime();
        try (RealCalls real = new RealCalls(w.backends(), cfg, () -> (System.nanoTime() - t0) / 1_000)) {
            List<CallRunner.Call> calls = List.of(
                    new CallRunner.Call(Dependency.RECOMMENDATIONS, 150_000, 1_000_000_000L, null),
                    new CallRunner.Call(Dependency.SHIPPING, 10_000, 1_000_000_000L, null));
            List<CallRunner.Outcome> out = real.run(new PageRequest("r", "eu", "sku-1", "u"), 0, calls,
                    (System.nanoTime() - t0) / 1_000);
            assertEquals(CallRunner.Kind.TIMEOUT, out.get(1).kind(), "it answered 30 ms after its own timeout");
        }
    }

    @Test
    void aPriceOutageOnAColdProductRemovesTheBuyBoxButKeepsThePage() {
        World w = World.eu(Config.defaults());
        w.fault(Fault.errors("eu", Dependency.PRICE, 0, 100, 1.0));
        Page p = w.render("eu", "sku-9", 1);
        assertEquals(PageStatus.DEGRADED, p.status());
        assertFalse(p.buyable());
        assertEquals(Source.MISSING, p.components().get(Dependency.PRICE).source());
        assertEquals(0.3, p.revenueFraction(), 1e-9, "only the browsing value is left");
    }

    @Test
    void approximateInventoryShowsInStockOnlyAboveTheSafeThreshold() {
        Config cfg = Config.defaults();
        World w = World.eu(cfg);
        w.backends().setStock("sku-5", 4);
        w.backends().setStock("sku-6", 400);
        w.render("eu", "sku-5", 1);
        w.render("eu", "sku-6", 1);
        w.fault(Fault.errors("eu", Dependency.INVENTORY, 2, 100, 1.0));
        Map<?, ?> low = (Map<?, ?>) w.render("eu", "sku-5", 10).components().get(Dependency.INVENTORY).value();
        Map<?, ?> high = (Map<?, ?>) w.render("eu", "sku-6", 10).components().get(Dependency.INVENTORY).value();
        assertEquals("limited, confirmed at checkout", low.get("label"));
        assertEquals("in stock", high.get("label"));
        assertEquals(true, high.get("confirmAtCheckout"));
        Map<?, ?> cold = (Map<?, ?>) w.render("eu", "sku-7", 10).components().get(Dependency.INVENTORY).value();
        assertEquals("availability confirmed at checkout", cold.get("label"));
    }

    @Test
    void aHungDependencyCostsItsTimeoutNotThePage() {
        World w = World.eu(Config.defaults());
        w.fault(Fault.hang("eu", Dependency.ADS, 0, 100));
        Page p = w.render("eu", "sku-1", 1);
        assertEquals(Source.HIDDEN, p.components().get(Dependency.ADS).source());
        assertEquals("timeout", p.components().get(Dependency.ADS).reason());
        assertTrue(p.latencyMicros() <= Config.defaults().spec(Dependency.ADS).timeoutMicros() + 5_000);
        assertEquals(0.95, p.revenueFraction(), 1e-9);
    }

    @Test
    void aPageThatWaitedOutItsBudgetInTheQueueIsNotRendered() {
        World w = World.eu(Config.defaults());
        Page p = w.pages().failQueued(new PageRequest("r1", "eu", "sku-1", "u"), 0, 200_000);
        assertEquals(PageStatus.FAILED, p.status());
        assertEquals("queue_timeout", p.failure());
    }

    @Test
    void aPageIsShedWhenTheCpuBacklogIsLongerThanItsBudget() {
        World w = World.eu(Config.defaults());
        w.pages().modelCpu(Map.of("eu", 100.0)); // 100 units a second: a page of 4.8 units takes 48 ms
        List<String> failures = new ArrayList<>();
        for (int i = 0; i < 6; i++) { // six pages at the same moment
            Page p = w.pages().render(new PageRequest("r" + i, "eu", "sku-1", "u"), 0, 0,
                    new VirtualCalls(w.backends(), w.config()), (t, r) -> { });
            failures.add(String.valueOf(p.failure()));
        }
        assertEquals("shed", failures.get(5), "240 ms of work are already ahead of it: " + failures);
        assertEquals(240_000, w.pages().cpuQueue("eu").backlogMicros(0), "the shed page added none");
    }

    @Test
    void level3MakesNoCallsAndServesFromCacheAndDefaults() {
        World w = World.eu(Config.defaults());
        w.render("eu", "sku-1", 1);
        w.pages().controller("eu").override(3, w.now());
        Page p = w.render("eu", "sku-1", 5);
        assertEquals(0, w.lastCalls().size());
        assertEquals(3, p.level());
        assertTrue(p.buyable(), "cached price and approximate stock keep the buy box");
        assertEquals("level_3", p.components().get(Dependency.REVIEWS).reason());
    }

    @Test
    void checkoutChargesTheLivePriceAndNeverSellsStockThatIsNotThere() {
        World w = World.eu(Config.defaults());
        w.backends().setPrice("sku-3", 1500);
        w.backends().setStock("sku-3", 1);
        CheckoutService.Outcome ok = w.checkout().checkout("eu", "sku-3", 1, 1500, 1);
        assertEquals(CheckoutService.Result.CHARGED, ok.result());
        assertEquals(0, ok.stockAfter());
        assertEquals(CheckoutService.Result.OUT_OF_STOCK, w.checkout().checkout("eu", "sku-3", 1, 1500, 2).result());
        w.backends().setStock("sku-3", 5);
        CheckoutService.Outcome changed = w.checkout().checkout("eu", "sku-3", 1, 1400, 3);
        assertEquals(CheckoutService.Result.PRICE_CHANGED, changed.result());
        assertEquals(1500, changed.livePriceMinor());
        assertEquals(0, changed.chargedMinor());
    }

    @Test
    void checkoutRefusesAtOnceWhenTheCartIsDownEvenBeforeTheMonitorNotices() {
        World w = World.eu(Config.defaults());
        w.backends().setPrice("sku-3", 1500);
        w.backends().setStock("sku-3", 5);
        w.fault(Fault.errors("eu", Dependency.CART, 0, 100, 1.0));
        assertTrue(w.pages().writable("eu"), "no probe has failed yet");
        CheckoutService.Outcome o = w.checkout().checkout("eu", "sku-3", 1, 1500, 1);
        assertEquals(CheckoutService.Result.READ_ONLY, o.result());
        assertEquals(0, o.chargedMinor());
        assertEquals(5, w.backends().stock("sku-3"), "no stock was taken for an order nobody recorded");
    }

    @Test
    void theWritePathMonitorPutsARegionInReadOnlyMode() {
        World w = World.eu(Config.defaults());
        w.fault(Fault.errors("eu", Dependency.CART, 0, 100, 1.0));
        Page p = w.render("eu", "sku-1", 5);
        assertTrue(p.readOnly());
        assertFalse(p.buyable());
        assertTrue(p.degradedParts().contains("cart=read-only"));
        assertEquals(CheckoutService.Result.READ_ONLY,
                w.checkout().checkout("eu", "sku-1", 1, 1, w.now()).result());
    }

    @Test
    void cpuCostPerPageFallsWithEachLevel() {
        World w = World.eu(Config.defaults());
        assertEquals(4.8, w.pages().pageCpu(0), 1e-9);
        assertEquals(2.8, w.pages().pageCpu(1), 1e-9);
        assertEquals(1.6, w.pages().pageCpu(2), 1e-9);
        assertEquals(1.0, w.pages().pageCpu(3), 1e-9);
    }
}
